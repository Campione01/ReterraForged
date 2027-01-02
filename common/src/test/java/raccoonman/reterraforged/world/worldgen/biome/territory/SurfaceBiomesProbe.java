package raccoonman.reterraforged.world.worldgen.biome.territory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.function.BiFunction;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import com.mojang.datafixers.util.Either;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.Lifecycle;
import com.terraformersmc.biolith.impl.biome.BiomeCoordinator;

import dev.worldgen.lithostitched.api.event.AddBiomeInjectorsEvent;
import dev.worldgen.lithostitched.api.registry.LithostitchedRegistries;
import dev.worldgen.lithostitched.api.worldgen.biomeinjector.BiomeInjector;
import dev.worldgen.lithostitched.impl.worldgen.biomeinjector.ForcePlacement;
import dev.worldgen.lithostitched.impl.worldgen.biomeinjector.internal.InjectorBiomeSource;
import dev.worldgen.lithostitched.impl.worldgen.biomeinjector.internal.ParameterMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.QuartPos;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.RegistryDataLoader;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.RegistryLayer;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.repository.ServerPacksSource;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import net.minecraft.tags.BiomeTags;
import net.minecraft.tags.TagKey;
import net.minecraft.tags.TagLoader;
import net.minecraft.util.InclusiveRange;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterLists;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.dimension.BuiltinDimensionTypes;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseRouter;
import net.minecraft.world.level.levelgen.NoiseSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.registries.RTFRegistries;
import raccoonman.reterraforged.world.worldgen.BiomeLocateAccess;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.HydrologySearch;
import raccoonman.reterraforged.world.worldgen.RTFRandomState;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.biome.Humidity;
import raccoonman.reterraforged.world.worldgen.biome.Temperature;
import raccoonman.reterraforged.world.worldgen.biome.territory.SurfaceBiomes.Snapshot;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialMarks;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlayRegistry;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.LandTemperature;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.terrain.Terrain;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.IslandGenerationPolicy;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler.Field;
import raccoonman.reterraforged.world.worldgen.densityfunction.RTFDensityFunctions;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialWorldBinding;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;
import raccoonman.reterraforged.world.worldgen.structure.StrongholdRingLookup;
import raccoonman.reterraforged.world.worldgen.structure.locate.ColumnBiomesAccess;

/** A program of {@link SurfaceBiomesTest}: the game's own biomes on RTF's terrain, once in a new world and once in an existing one. */
public final class SurfaceBiomesProbe {
	private static final long SEED = 42;
	private static final int MIN_Y = -64, HEIGHT = 384, SEA_LEVEL = 63, BLOCKS_PER_HEIGHT = 256;
	private static final int PLACES_PER_AXIS = 48, BLOCKS_APART = 1361;
	/** Above everything, in the ground, where the game's caves can be, and where the deep dark can. */
	private static final int[] BELOW_THE_SURFACE = {-150, 0, 18, 60, 160};
	/** RTF puts no cave biome so near below the ground, in whole quarts. */
	private static final int NO_CAVES_BLOCKS = 28;
	/** Below the surface of a column where every thread asks once more. */
	private static final int CAVE_BLOCKS = 80;
	private static final int THREADS = 8;
	/** One column of so many is asked for by all threads at once, so that several meet at the same tile. */
	private static final int COLUMNS_FOR_ONE_BY_ALL = 64;
	/** The tags that a column can get in any terrain region, and those that make it a land of its own there. */
	private static final List<Terrain> SHORES = List.of(TerrainType.FLATS, TerrainType.COAST, TerrainType.BEACH, TerrainType.LAKE);
	private static final List<Terrain> NOT_OF_THE_REGION = List.of(TerrainType.RIVER, TerrainType.WETLAND, TerrainType.MOUNTAIN_CHAIN);

	private record Place(int quartX, int quartY, int quartZ) { }

	private final RegistryAccess game;
	private final Registry<Biome> biomes;
	private final Holder<Biome> relic, replacement, inDeserts, inLushCaves;
	/** Where the biome source alone would have lush caves in a new world. */
	private final Set<Place> underWetLand = new LinkedHashSet<>();

	private SurfaceBiomesProbe() throws Exception {
		this.game = gameRegistries();
		this.biomes = this.game.registryOrThrow(Registries.BIOME);
		// The game places none of them in the overworld.
		this.relic = this.biomes.getHolderOrThrow(Biomes.THE_VOID);
		this.replacement = this.biomes.getHolderOrThrow(Biomes.CRIMSON_FOREST);
		this.inDeserts = this.biomes.getHolderOrThrow(Biomes.WARPED_FOREST);
		this.inLushCaves = this.biomes.getHolderOrThrow(Biomes.SOUL_SAND_VALLEY);
	}

	public static void main(String[] args) throws Exception {
		TestContexts.bootstrapMinecraft();
		var program = new SurfaceBiomesProbe();
		try (World planner = program.new World(TestContexts.withRules(TestContexts.preset(), WorldRules.CURRENT), false)) {
			planner.coldPlannerRead();
		}
		try (World created = program.new World(managed(), false); World modded = program.new World(managed(), true)) {
			program.temperateFootAndSnowySummit(SurfaceBiomes.of(created.state));
			program.landIsShared(created);
			program.rareBiomesStayRare(created);
			program.anyOrderAndThreadAndACopyGiveTheSame(created);
			program.anyOrderAndThreadAndACopyGiveTheSame(modded);
			program.theMapOfTheModsShowsTheSame(created);
			program.chunksHaveWhatTheSourceSays(created);
			program.lakesLieInTheSameLand(created);
			program.narrowWaterLiesInTheLandOfItsBanks(created);
			program.aVolcanoIsOne(created);
			program.aSearchLeavesNothingForGeneration(created);
			program.placingRingsLeavesNothingForGeneration(created);
			program.otherModsKeepTheirPlacements(created, modded);
			program.biomesInsideOthersStayWhereTheirModPutsThem(created, modded);
			CaveBordersProbe.rebind(created.state, program.biomes.asLookup(), () -> program.chunksHaveWhatTheSourceSays(created));
			created.close();
			assertNull(SurfaceBiomes.of(created.state), "a closed dimension");
		}
		try (World withoutHydrology = program.new World(managed(), false, Level.OVERWORLD, null)) {
			program.aFinishedTileCountsAtOnce(withoutHydrology);
			withoutHydrology.ordinaryPlannerRead();
		}
		try (World existing = program.new World(TestContexts.preset(), false); World off = program.new World(CaveBordersProbe.unmanaged(), false, Level.OVERWORLD, null)) {
			program.theBiomeSourceDecidesAlone(existing);
			program.theBiomeSourceDecidesAlone(off);
			existing.ordinaryPlannerRead();
			off.ordinaryPlannerRead();
		}
		var elsewhere = ResourceKey.create(Registries.DIMENSION, ResourceLocation.parse("other_mod:land"));
		try (World other = program.new World(managed(), false, elsewhere, new Lakes())) {
			program.theBiomeSourceDecidesAlone(other);
		}
		// Last, because from now on nobody can read the biomes that come through Lithostitched.
		AddBiomeInjectorsEvent.EVENT.register((registries, consumer) -> {
			throw new IllegalStateException("not the library that RTF knows");
		});
		try (World unreadable = program.new World(managed(), false)) {
			program.onlyTheRainOfTheCavesStays(unreadable);
		}
	}

	private static Preset managed() {
		return TestContexts.withRules(TestContexts.preset(), WorldRules.BIOME_MANAGEMENT);
	}

	private void temperateFootAndSnowySummit(SurfaceBiomes biomes) {
		Preset preset = managed();
		preset.rivers().hydrologyMode = HydrologyMode.FLAT;
		var context = GeneratorContext.makeCached(preset, TestContexts.noise(preset), -2745774270224659895L, 3, 4, false, null);
		try {
			var map = context.lookup.getHeightmap();
			var cell = new Cell.BiomeSample();
			int x = QuartPos.toBlock(QuartPos.fromBlock(5229)), z = QuartPos.toBlock(QuartPos.fromBlock(1569));
			assertTrue(context.lookup.applyCell(cell, x, z, true, true));
			var point = FluvialMarks.landClimate(cell, map);
			assertEquals(2, BiomeHomes.temperatureLevel(point.temperature()));
			assertTrue(point.erosion() < Climate.quantizeCoord(-0.375F));
			float territory = cell.macroBiomeId, area = cell.biomeRegionId, warmth = Field.WARMTH.read(cell, map);
			float formation = Formation.of(cell, map);
			assertTrue(biomes.surfaceBiome(point, cell.height, territory, area, formation, warmth).is(Biomes.FLOWER_FOREST));
			assertTrue(biomes.surfaceBiome(point, map.levels().water(120), territory, area, formation, warmth).is(Biomes.FLOWER_FOREST));
			assertTrue(biomes.surfaceBiome(point, map.levels().water(240), territory, area, formation, warmth).is(Biomes.SNOWY_SLOPES));
			assertTrue(biomes.surfaceBiome(point, cell.height, territory, area, formation, warmth).is(Biomes.FLOWER_FOREST));
			for (int[] slope : new int[][] {{5248, 1720}, {5256, 1720}, {5160, 1644}}) {
				assertTrue(context.lookup.applyCell(cell.reset(), slope[0], slope[1], true, true));
				assertEquals(2, BiomeHomes.temperatureLevel(FluvialMarks.landClimate(cell, map).temperature()));
				assertTrue(biomes.surfaceBiome(FluvialMarks.landClimate(cell, map), cell.height, cell.macroBiomeId, cell.biomeRegionId,
					Formation.of(cell, map), Field.WARMTH.read(cell, map)).is(Biomes.FLOWER_FOREST));
			}
		} finally {
			context.close();
		}
	}

	private void landIsShared(World world) {
		SurfaceBiomes shared = SurfaceBiomes.of(world.state);
		assertNotNull(shared);
		Set<Holder<Biome>> caves = Stream.of(Biomes.LUSH_CAVES, Biomes.DRIPSTONE_CAVES, Biomes.DEEP_DARK).map(this.biomes::getHolderOrThrow).collect(Collectors.toSet());
		assertEquals(caves, shared.snapshot().land().caves().stream().map(cave -> this.biomes.getHolderOrThrow(cave.biome())).collect(Collectors.toSet()));
		Climate.Sampler plain = world.plainSampler(), ofSurface = world.plainSampler(world.state.router().vegetation(), DensityFunctions.zero());
		Climate.Sampler carried = world.plainSampler();
		SurfaceBiomes.carry(world.state.sampler(), carried);
		Map<String, Integer> seen = new HashMap<>();
		int columns = 0;
		for (Place column : world.places()) {
			columns++;
			Holder<Biome> surface = null;
			for (int below : BELOW_THE_SURFACE) {
				int y = column.quartY() - QuartPos.fromBlock(below);
				var place = new DensityFunction.SinglePointContext(QuartPos.toBlock(column.quartX()), QuartPos.toBlock(y), QuartPos.toBlock(column.quartZ()));
				boolean inTheGround = plain.depth().compute(place) >= 0.1F;
				Holder<Biome> asked = world.source.getNoiseBiome(column.quartX(), y, column.quartZ(), world.state.sampler());
				// The table keeps the row it has found last where two fit equally well, so the question without RTF follows at once.
				Holder<Biome> found = world.table.getNoiseBiome(column.quartX(), y, column.quartZ(), inTheGround ? ofSurface : plain);
				String where = column + " at " + y + ": " + name(found) + " became " + name(asked);
				if (caves.contains(asked)) {
					assertTrue(below > NO_CAVES_BLOCKS, where);
				} else if (shared.isLand(found)) {
					assertTrue(shared.isLand(asked), where);
				} else {
					assertSame(found, asked, where);
				}
				if (below <= 0 && shared.isLand(asked)) {
					var point = plain.sample(column.quartX(), y, column.quartZ());
					var climate = LandClimate.of(BiomeHomes.temperatureLevel(point.temperature()), BiomeHomes.humidityLevel(point.humidity()));
					assertTrue(shared.snapshot().land().biomes().stream().anyMatch(biome -> asked.is(biome.biome()) && mayStandIn(biome, climate)), where + " in " + climate);
				}
				if (below < 0) {
					surface = asked;
				} else if (shared.isLand(asked)) {
					assertSame(surface, asked, where + ", one biome from the sky into the ground");
				}
				assertSame(asked, SurfaceBiomes.resolve(column.quartX(), y, column.quartZ(), world.state.sampler(), world.source), "the public entry");
				assertSame(asked, world.source.getNoiseBiome(column.quartX(), y, column.quartZ(), carried), "a sampler that it was carried to");
				if (world.table.getNoiseBiome(column.quartX(), y, column.quartZ(), plain).is(Biomes.LUSH_CAVES)) {
					this.underWetLand.add(new Place(column.quartX(), y, column.quartZ()));
				}
				if (caves.contains(asked)) seen.merge("caves " + below, 1, Integer::sum);
				seen.merge(shared.isLand(asked) ? asked == found ? "land as before" : "other land" : asked.is(BiomeTags.IS_OCEAN) ? "ocean" : name(asked), 1, Integer::sum);
			}
		}
		for (String kind : List.of("land as before", "other land", "ocean", "minecraft:river", "minecraft:beach", "minecraft:lush_caves", "minecraft:dripstone_caves", "minecraft:deep_dark")) {
			assertTrue(seen.containsKey(kind), kind + " is missing in " + seen);
		}
		// So far below the surface every occupied square counts. The deep dark has more of them further down.
		assertEquals(0.25, seen.get("caves 60") / (double) columns, 0.03);
		assertTrue(seen.get("caves 160") > seen.get("caves 60"), seen.toString());
	}

	/** Only the open cold land of the game has guests: it has no biome of its own that is common there. */
	private static boolean mayStandIn(LandBiome biome, LandClimate climate) {
		return biome.isAtHomeIn(climate) || climate == LandClimate.COLD_OPEN && Math.abs(biome.level() - climate.temperatureLevel() * LandBiome.MILLIONTHS) <= LandBiome.MILLIONTHS;
	}

	/** Percent of the plains and hills of a climate over many territories, in a world with the game's biomes only: worked out apart from this code. */
	private void rareBiomesStayRare(World world) {
		this.assertShares(world, Temperature.LEVEL_0, Humidity.LEVEL_0, Set.of("snowy_plains"), Map.of("snowy_plains", 91.2, "ice_spikes", 8.8));
		this.assertShares(world, Temperature.LEVEL_1, Humidity.LEVEL_0, Set.of("plains"), Map.of("plains", 96.2, "meadow", 3.3, "cherry_grove", 0.4));
		this.assertShares(world, Temperature.LEVEL_2, Humidity.LEVEL_1, Set.of("plains"),
			Map.of("plains", 80.1, "flower_forest", 8.5, "sunflower_plains", 8.5, "meadow", 1.5, "cherry_grove", 1.5));
		this.assertShares(world, Temperature.LEVEL_4, Humidity.LEVEL_0, Set.of("desert", "badlands"),
			Map.of("desert", 67.1, "badlands", 19.4, "wooded_badlands", 9.0, "eroded_badlands", 4.5));
	}

	private void assertShares(World world, Temperature temperature, Humidity humidity, Set<String> leading, Map<String, Double> expected) {
		Map<String, Double> found = this.shares(world, temperature, humidity, leading);
		assertEquals(expected.keySet(), found.keySet());
		expected.forEach((biome, percent) -> assertEquals(percent, 100 * found.get(biome), 1.0, () -> biome + " in " + found));
	}

	/** @param leading the only biomes that may have most of a territory */
	private Map<String, Double> shares(World world, Temperature temperature, Humidity humidity, Set<String> leading) {
		SurfaceBiomes shared = SurfaceBiomes.of(world.state);
		var plains = Climate.target(temperature.mid(), humidity.mid(), 0.4F, 0.2F, 0, -0.3F);
		float high = 200.0F / BLOCKS_PER_HEIGHT;
		// Every territory with areas of its own, and few enough that each number is another one.
		int territories = 20_000, areas = 200;
		Map<String, Double> shares = new HashMap<>();
		for (int territory = 0; territory < territories; territory++) {
			Map<String, Integer> found = new HashMap<>();
			// Each step of the belt equally often.
			float warmth = (territory % BiomeDraw.STEPS + 0.5F) / BiomeDraw.STEPS;
			for (int area = 0; area < areas; area++) {
				float number = (territory * areas + area) / (float) (territories * areas);
				Holder<Biome> biome = shared.landBiome(plains, high, territory / (float) territories, number, Formation.NONE, warmth);
				found.merge(biome.unwrapKey().orElseThrow().location().getPath(), 1, Integer::sum);
			}
			var first = found.entrySet().stream().max(Map.Entry.comparingByValue()).orElseThrow();
			assertTrue(leading.contains(first.getKey()), () -> found.toString());
			found.forEach((biome, count) -> shares.merge(biome, count / (double) (territories * areas), Double::sum));
		}
		return shares;
	}

	private void anyOrderAndThreadAndACopyGiveTheSame(World world) throws Exception {
		record Question(World asked, int column) { }

		List<Place> land = world.land();
		List<Holder<Biome>> expected = land.stream().map(world.columns()::get).toList(), below = land.stream().map(world.caves::get).toList();
		assertTrue(new HashSet<>(below).size() > new HashSet<>(expected).size(), "no cave biomes below the land");

		var json = Snapshot.CODEC.encodeStart(JsonOps.INSTANCE, SurfaceBiomes.of(world.state).snapshot()).getOrThrow();
		Snapshot copy = Snapshot.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow();
		assertEquals(json, Snapshot.CODEC.encodeStart(JsonOps.INSTANCE, copy).getOrThrow());
		var broken = json.deepCopy();
		broken.getAsJsonObject().getAsJsonArray("land").remove(0);
		assertTrue(Snapshot.CODEC.parse(JsonOps.INSTANCE, broken).isError(), "data that lacks a number");
		try (World other = new World(managed(), world.modded); var workers = Executors.newFixedThreadPool(THREADS)) {
			SurfaceBiomes.of(copy, this.biomes.asLookup()).bind(other.state);
			List<Callable<Void>> tasks = new ArrayList<>();
			for (int thread = 0; thread < THREADS; thread++) {
				// Every column is asked for once in the world and once in the copy, by two threads, because each question needs its tile again.
				List<Question> order = new ArrayList<>();
				for (int i = 0; i < land.size(); i++) {
					boolean byAll = i % COLUMNS_FOR_ONE_BY_ALL == 0;
					if (byAll || i % THREADS == thread) order.add(new Question(world, i));
					if (byAll || (i + 1) % THREADS == thread) order.add(new Question(other, i));
				}
				Collections.shuffle(order, new Random(thread));
				tasks.add(() -> {
					for (Question question : order) {
						Place column = land.get(question.column());
						assertSame(expected.get(question.column()), question.asked().biome(column), column::toString);
						assertSame(below.get(question.column()), question.asked().caveBelow(column), () -> "below " + column);
					}
					return null;
				});
			}
			for (var task : workers.invokeAll(tasks)) task.get();
		}
	}

	/** The page for the biome mods, which has read the registries before there was a world, names the biome that the world has. */
	private void theMapOfTheModsShowsTheSame(World world) {
		var lookup = world.context().generatorContext().lookup;
		var placement = BiomeOverview.read(world.registries(managed(), world.modded)).placement(managed(), lookup.getHeightmap());
		List<Place> land = world.land();
		assertTrue(land.size() > 100, land.size() + " places on land");
		for (Place column : land) assertEquals(world.columns().get(column).unwrapKey().orElseThrow(), placement.biome(world.cells.get(column)), () -> "at " + column);
	}

	private void chunksHaveWhatTheSourceSays(World world) {
		SurfaceBiomes shared = SurfaceBiomes.of(world.state);
		List<LandBiomes.Cave> caves = shared.snapshot().land().caves();
		boolean coast = false, cave = false;
		for (ChunkPos position : world.differentChunks()) {
			List<Set<Holder<Biome>>> found = new ArrayList<>();
			for (int column = 0; column < 16; column++) {
				found.add(ColumnBiomesAccess.at(world.generator, world.state.sampler(), world.context().generatorContext(),
					position.getMinBlockX() + (column & 3) * 4, position.getMinBlockZ() + (column >> 2) * 4));
			}
			ChunkAccess chunk = world.chunkWithBiomes(position);
			int land = 0, water = 0;
			for (int column = 0; column < 16; column++) {
				int quartX = QuartPos.fromSection(position.x) + (column & 3), quartZ = QuartPos.fromSection(position.z) + (column >> 2);
				for (int quartY = QuartPos.fromBlock(MIN_Y); quartY < QuartPos.fromBlock(MIN_Y + HEIGHT); quartY++) {
					String where = quartX + " " + quartY + " " + quartZ;
					Holder<Biome> stored = chunk.getNoiseBiome(quartX, quartY, quartZ);
					Holder<Biome> asked = world.source.getNoiseBiome(quartX, quartY, quartZ, world.state.sampler());
					assertEquals(shared.isLand(stored), shared.isLand(asked), where);
					boolean inCave = caves.stream().anyMatch(row -> stored.is(row.biome()));
					cave |= inCave;
					if (shared.isLand(stored) || inCave) assertSame(stored, asked, where);
					assertTrue(found.get(column).contains(stored), () -> name(stored) + " at " + where + " is unknown to a structure search");
				}
				if (shared.isLand(chunk.getNoiseBiome(quartX, QuartPos.fromBlock(MIN_Y + HEIGHT - 1), quartZ))) land++;
				else water++;
			}
			coast |= land > 0 && water > 0;
		}
		assertTrue(coast, "no chunk with land and water");
		assertTrue(cave, "no chunk with a cave biome");
	}

	private void lakesLieInTheSameLand(World world) {
		SurfaceBiomes shared = SurfaceBiomes.of(world.state);
		int frozen = 0, open = 0;
		var cell = new Cell.BiomeSample();
		for (int i = 0; i < Lakes.PER_AXIS * Lakes.PER_AXIS; i++) {
			int blockX = Lakes.centre(i % Lakes.PER_AXIS), blockZ = Lakes.centre(i / Lakes.PER_AXIS - Lakes.PER_AXIS / 2);
			world.context().generatorContext().lookup.applyCell(cell.reset(), blockX, blockZ, false, true);
			assertNotNull(cell.fluvialLakeLandBiome);
			Holder<Biome> asked = world.source.getNoiseBiome(QuartPos.fromBlock(blockX), QuartPos.fromBlock(Lakes.WATER_Y), QuartPos.fromBlock(blockZ), world.state.sampler());
			String where = name(asked) + " in the lake at " + blockX + " " + blockZ;
			if (cell.fluvialRiverClimate) {
				assertFalse(shared.isLand(asked), where);
				open++;
			} else {
				assertSame(asked.value(), cell.fluvialLakeLandBiome, where);
				frozen++;
			}
		}
		assertTrue(frozen > 0 && open > 0, frozen + " frozen lakes, " + open + " open ones");
	}

	/** Streams of five blocks and the rims of lakes just above the sea, where low ground is wet. */
	private void narrowWaterLiesInTheLandOfItsBanks(World world) {
		SurfaceBiomes shared = SurfaceBiomes.of(world.state);
		Climate.Sampler plain = world.plainSampler();
		DensityFunction territories = world.context().wrap(new CellSampler.Marker(Field.TERRITORY)), areas = world.context().wrap(new CellSampler.Marker(Field.BIOME_REGION));
		DensityFunction formations = world.context().wrap(new CellSampler.Marker(Field.FORMATION)), warmths = world.context().wrap(new CellSampler.Marker(Field.WARMTH));
		int wetBanks = 0, wetBeds = 0;
		var cell = new Cell.BiomeSample();
		for (int i = 0; i < Lakes.PER_AXIS * Lakes.LOW_ROWS; i++) {
			int row = Lakes.PER_AXIS / 2 + i / Lakes.PER_AXIS, middle = Lakes.centre(i % Lakes.PER_AXIS), blockZ = Lakes.centre(row);
			for (int blockX : List.of(middle + Lakes.RIM, middle + Lakes.STREAM)) {
				var place = new DensityFunction.SinglePointContext(blockX, Lakes.lowWaterY(blockZ), blockZ);
				int quartX = QuartPos.fromBlock(blockX), quartY = QuartPos.fromBlock(place.blockY()), quartZ = QuartPos.fromBlock(blockZ);
				var point = plain.sample(quartX, quartY, quartZ);
				float territory = (float) territories.compute(place), area = (float) areas.compute(place), formation = (float) formations.compute(place), warmth = (float) warmths.compute(place);
				Holder<Biome> bank = shared.landBiome(point, Lakes.lowGround(blockZ), territory, area, formation, warmth);
				if (bank == null) continue;
				Holder<Biome> asked = world.source.getNoiseBiome(quartX, quartY, quartZ, world.state.sampler());
				String where = name(asked) + " in the water at " + blockX + " " + blockZ;
				assertSame(bank, asked, where);
				if (blockX == middle + Lakes.RIM) {
					world.context().generatorContext().lookup.applyCell(cell.reset(), blockX, blockZ, false, true);
					assertSame(asked.value(), cell.fluvialLakeLandBiome, where);
				}
				boolean wetBed = isWet(shared.landBiome(point, Lakes.lowBed(blockZ), territory, area, formation, warmth));
				if (isWet(bank) && !wetBed) wetBanks++;
				if (!isWet(bank) && wetBed) wetBeds++;
			}
		}
		assertTrue(wetBanks > 0 && wetBeds > 0, wetBanks + " only with wet banks, " + wetBeds + " only with a bed as low as wet ground");
	}

	/** All land of a volcano's region has the same number, in however many territories it lies, at the coast and round a lake too. */
	private void aVolcanoIsOne(World world) {
		var lookup = world.context().generatorContext().lookup;
		var heightmap = lookup.getHeightmap();
		// By the middles of their regions, because two regions can have the same random number.
		Map<List<Float>, Set<Float>> numbers = new HashMap<>(), territories = new HashMap<>();
		var cell = new Cell();
		int others = 0;
		for (Place column : world.columns().keySet()) {
			int middleX = QuartPos.toBlock(column.quartX()), middleZ = QuartPos.toBlock(column.quartZ());
			lookup.applyCell(cell.reset(), middleX, middleZ, false, true);
			float volcano = Field.FORMATION.read(cell, heightmap);
			if (!Formation.isVolcano(volcano)) {
				if (cell.terrain != TerrainType.FLATS) continue;
				others++;
				for (Terrain terrain : SHORES) assertEquals(Formation.NONE, formation(cell, terrain, heightmap), () -> terrain.getName() + " beside the plains at " + column);
				continue;
			}
			for (Terrain terrain : SHORES) assertEquals(volcano, formation(cell, terrain, heightmap), () -> terrain.getName() + " of the volcano at " + column);
			for (Terrain terrain : NOT_OF_THE_REGION) assertEquals(Formation.NONE, formation(cell, terrain, heightmap), () -> terrain.getName() + " on the volcano at " + column);
			List<Float> region = List.of(cell.terrainRegionCenterX, cell.terrainRegionCenterZ);
			for (int i = 0; i < 13 * 13; i++) {
				lookup.applyCell(cell.reset(), middleX + (i % 13 - 6) * 100, middleZ + (i / 13 - 6) * 100, false, true);
				boolean land = Climate.quantizeCoord(Field.CONTINENT.read(cell, heightmap)) > BiomeHomes.LAND
					&& !NOT_OF_THE_REGION.contains(cell.terrain) && !IslandGenerationPolicy.isIslandTerrain(cell.terrain);
				if (land && region.equals(List.of(cell.terrainRegionCenterX, cell.terrainRegionCenterZ))) {
					numbers.computeIfAbsent(region, key -> new HashSet<>()).add(Field.FORMATION.read(cell, heightmap));
					territories.computeIfAbsent(region, key -> new HashSet<>()).add(Field.TERRITORY.read(cell, heightmap));
				}
			}
		}
		assertTrue(others > 0, "no plains");
		assertTrue(numbers.values().stream().allMatch(found -> found.size() == 1), numbers.toString());
		assertTrue(numbers.values().stream().distinct().count() > 1, "one number for all volcanoes: " + numbers);
		assertTrue(territories.values().stream().anyMatch(found -> found.size() > 1), "no volcano across two territories: " + territories);
	}

	/** The number of the same column if it had another tag. */
	private static float formation(Cell cell, Terrain terrain, Heightmap heightmap) {
		Terrain own = cell.terrain;
		cell.terrain = terrain;
		float formation = Field.FORMATION.read(cell, heightmap);
		cell.terrain = own;
		return formation;
	}

	/** On one thread, on which nobody else asks in between. */
	private void aSearchLeavesNothingForGeneration(World created) throws Exception {
		Place river = created.first(biome -> biome.is(Biomes.RIVER));
		try (World undecided = new World(managed(), false, Level.OVERWORLD, new UndecidedLakes())) {
			var origin = new BlockPos(QuartPos.toBlock(river.quartX()), QuartPos.toBlock(river.quartY()), QuartPos.toBlock(river.quartZ()));
			var answer = BiomeLocateAccess.at(undecided.source, undecided.state.sampler(), undecided.context().generatorContext().fluvialOverlay(),
				LevelHeightAccessor.create(MIN_Y, HEIGHT), origin, this.biomes.getHolderOrThrow(Biomes.RIVER));
			assertNull(answer.found(), "a river that is not decided yet");
			assertTrue(answer.unsettled(), "hydrology can still make a river there");
			assertSame(created.biome(river), undecided.biome(river), "what a chunk takes after the search");
		}
	}

	/**
	 * Rings are placed on RTF's own terrain, which has none of the lakes. On one thread, one question directly after the other, and each of the two
	 * comes first in half of the lakes.
	 */
	private void placingRingsLeavesNothingForGeneration(World world) {
		SurfaceBiomes shared = SurfaceBiomes.of(world.state);
		var lookup = world.context().generatorContext().lookup;
		int afterGeneration = 0, afterRings = 0;
		for (int i = 0; i < Lakes.PER_AXIS * Lakes.PER_AXIS; i++) {
			int blockX = Lakes.centre(i % Lakes.PER_AXIS), blockZ = Lakes.centre(i / Lakes.PER_AXIS - Lakes.PER_AXIS / 2);
			var lake = new Place(QuartPos.fromBlock(blockX), QuartPos.fromBlock(MIN_Y + HEIGHT), QuartPos.fromBlock(blockZ));
			boolean ringsFirst = i % 2 == 0;
			Holder<Biome> first = ringsFirst ? StrongholdRingLookup.fromTerrain(lookup, () -> world.biome(lake)) : world.biome(lake);
			Holder<Biome> second = ringsFirst ? world.biome(lake) : StrongholdRingLookup.fromTerrain(lookup, () -> world.biome(lake));
			Holder<Biome> generated = ringsFirst ? second : first, placed = ringsFirst ? first : second;
			if (shared.isLand(generated) || !shared.isLand(placed)) continue;
			if (ringsFirst) afterRings++;
			else afterGeneration++;
		}
		assertTrue(afterGeneration > 0 && afterRings > 0, "lakes that are land for the rings: " + afterGeneration + " after generation, " + afterRings + " before it");
	}

	/**
	 * Without Realistic Hydrology a direct question reads the raw height until the tile is there. On one thread, and nothing else is asked in
	 * between: the same place before its tile, and again after it.
	 */
	private void aFinishedTileCountsAtOnce(World world) {
		var tiles = world.context().generatorContext().cache;
		var lookup = world.context().generatorContext().lookup;
		var surface = SurfaceBiomes.of(world.state);
		var ordinary = ManagedClimate.of(world.state.sampler()).place();
		var trial = world.plainSampler(world.state.router().vegetation(), DensityFunctions.zero());
		BiomeGround.Source ground = (x, z) -> {
			Cell cell = new Cell.BiomeSample();
			lookup.applyCell(cell, x, z, false, true);
			return BiomeGround.decide(cell, lookup.getHeightmap(), x, z, false, true, false, null, 1, Site.NONE);
		};
		surface.decideFor(trial, new ManagedClimate.Place(ordinary.territory(), ordinary.area(), ordinary.land(), ordinary.formation(),
			ordinary.warmth(), ordinary.ground(), ground));
		int wanted = 8, changed = 0;
		for (Place column : world.places()) {
			int chunkX = QuartPos.toSection(column.quartX()), chunkZ = QuartPos.toSection(column.quartZ());
			assertNull(tiles.provideAtChunkIfPresent(chunkX, chunkZ), () -> "a tile before the first question at " + column);
			// Down to where the last cave biomes begin, which follow the height of the ground.
			List<Place> places = IntStream.rangeClosed(0, QuartPos.fromBlock(CAVE_BLOCKS)).mapToObj(below -> new Place(column.quartX(), column.quartY() - below, column.quartZ())).toList();
			List<Holder<Biome>> before = places.stream().map(world::biome).toList();
			this.checkGround(world, column, surface, trial, ground);
			tiles.provideAtChunk(chunkX, chunkZ);
			this.checkGround(world, column, surface, trial, ground);
			List<Holder<Biome>> after = places.stream().map(world::biome).toList();
			Climate.Sampler another = world.plainSampler();
			SurfaceBiomes.carry(world.state.sampler(), another);
			assertEquals(places.stream().map(place -> world.source.getNoiseBiome(place.quartX(), place.quartY(), place.quartZ(), another)).toList(), after, () -> "with its tile at " + column);
			if (!before.equals(after) && ++changed == wanted) return;
		}
		throw new AssertionError("the tile changed the biomes in " + changed + " columns only");
	}

	private void checkGround(World world, Place column, SurfaceBiomes surface, Climate.Sampler trial, BiomeGround.Source ground) {
		int x = QuartPos.toBlock(column.quartX()), z = QuartPos.toBlock(column.quartZ());
		var lookup = world.context().generatorContext().lookup;
		Cell cell = new Cell.BiomeSample();
		lookup.applyCell(cell, x, z, false, true);
		var expected = surface.surfaceBiome(cell, lookup.getHeightmap(), ground.at(x, z));
		if (expected != null && surface.isLand(expected)) {
			assertSame(expected, SurfaceBiomes.resolve(column.quartX(), column.quartY(), column.quartZ(), trial, world.source), column::toString);
		}
	}

	private static boolean isWet(Holder<Biome> biome) {
		return biome.is(Biomes.SWAMP) || biome.is(Biomes.MANGROVE_SWAMP);
	}

	private void otherModsKeepTheirPlacements(World created, World modded) {
		int forced = 0, beaches = 0;
		SurfaceBiomes shared = SurfaceBiomes.of(modded.state);
		Climate.Sampler plain = modded.plainSampler();
		for (Place column : modded.places()) {
			Holder<Biome> before = created.columns().get(column), now = modded.biome(column);
			if (modded.isForced(plain.sample(column.quartX(), column.quartY(), column.quartZ()))) {
				assertSame(this.relic, now, () -> "forced at " + column);
				forced++;
			} else if (now == this.inDeserts) {
				assertTrue(before.is(Biomes.DESERT), () -> name(before) + " at " + column);
			} else if (shared.isLand(before)) {
				assertSame(before, now, () -> "land at " + column);
			} else if (before.is(Biomes.BEACH)) {
				assertSame(this.replacement, now, () -> "the other mod's beach at " + column);
				beaches++;
			}
		}
		assertTrue(forced > 0 && beaches > 0, forced + " forced, " + beaches + " replaced");
	}

	/**
	 * Another mod has a biome inside the deserts and one inside the lush caves. The first one needs a desert on the ground, by RTF's choice too. The
	 * other one says nothing about the ground: it lies where the biome source alone has it, but not close below the ground.
	 */
	private void biomesInsideOthersStayWhereTheirModPutsThem(World created, World modded) {
		Climate.Sampler plain = modded.plainSampler(), drier = modded.plainSampler(DensityFunctions.constant(Humidity.LEVEL_3.mid()));
		DensityFunction area = modded.context().wrap(new CellSampler.Marker(Field.BIOME_REGION));
		int inDeserts = 0, otherGround = 0, inCaves = 0, tooHigh = 0;
		// The ground lies up to three blocks above the bottom of its quart, from which the places below are counted.
		int closeBelow = NO_CAVES_BLOCKS - QuartPos.SIZE;
		for (Place column : modded.places()) {
			boolean desert = created.columns().get(column).is(Biomes.DESERT);
			Holder<Biome> ground = modded.biome(column);
			boolean placed = modded.source.getNoiseBiome(column.quartX(), column.quartY(), column.quartZ(), plain) == this.inDeserts;
			assertEquals(placed && desert, ground == this.inDeserts, () -> "the ground at " + column);
			if (placed && desert) inDeserts++;
			else if (placed) otherGround++;

			boolean wetCaves = area.compute(new DensityFunction.SinglePointContext(QuartPos.toBlock(column.quartX()), 0, QuartPos.toBlock(column.quartZ()))) < ManagedClimate.WET_CAVES;
			for (int below : new int[] {closeBelow, CAVE_BLOCKS}) {
				var place = new Place(column.quartX(), column.quartY() - QuartPos.fromBlock(below), column.quartZ());
				boolean lessRain = !wetCaves && plain.sample(place.quartX(), place.quartY(), place.quartZ()).humidity() >= Climate.quantizeCoord(Humidity.LEVEL_4.min());
				Holder<Biome> source = modded.source.getNoiseBiome(place.quartX(), place.quartY(), place.quartZ(), lessRain ? drier : plain), now = modded.biome(place);
				String where = name(source) + " became " + name(now) + " " + below + " blocks below " + column;
				assertEquals(source == this.inLushCaves && below == CAVE_BLOCKS, now == this.inLushCaves, where);
				if (now == this.inDeserts) assertTrue(ground == this.inDeserts || source == now && desert, where);
				if (source != this.inLushCaves) continue;
				if (below < CAVE_BLOCKS) tooHigh++;
				else inCaves++;
			}
		}
		String counts = inDeserts + " in deserts, " + otherGround + " on other ground, " + inCaves + " in caves, " + tooHigh + " close below the ground";
		assertTrue(inDeserts > 0 && otherGround > 0 && inCaves > 0 && tooHigh > 0, counts);
	}

	/** In an existing world, and in every dimension but the overworld. */
	private void theBiomeSourceDecidesAlone(World world) {
		assertNull(SurfaceBiomes.of(world.state));
		Climate.Sampler plain = world.plainSampler();
		for (Place column : world.places()) {
			for (int below : BELOW_THE_SURFACE) {
				int y = column.quartY() - QuartPos.fromBlock(below);
				Holder<Biome> asked = world.source.getNoiseBiome(column.quartX(), y, column.quartZ(), world.state.sampler());
				assertSame(world.table.getNoiseBiome(column.quartX(), y, column.quartZ(), plain), asked);
				assertSame(asked, SurfaceBiomes.resolve(column.quartX(), y, column.quartZ(), world.state.sampler(), world.source));
			}
		}
	}

	/** In a new world with a library that RTF cannot read. */
	private void onlyTheRainOfTheCavesStays(World world) {
		assertNull(SurfaceBiomes.of(world.state));
		Climate.Sampler plain = world.plainSampler(), drier = world.plainSampler(DensityFunctions.constant(Humidity.LEVEL_3.mid()));
		DensityFunction area = world.context().wrap(new CellSampler.Marker(Field.BIOME_REGION));
		int lush = 0, fewer = 0;
		for (Place cave : this.underWetLand) {
			boolean lessRain = area.compute(new DensityFunction.SinglePointContext(QuartPos.toBlock(cave.quartX()), 0, QuartPos.toBlock(cave.quartZ()))) >= ManagedClimate.WET_CAVES;
			Holder<Biome> expected = world.table.getNoiseBiome(cave.quartX(), cave.quartY(), cave.quartZ(), lessRain ? drier : plain);
			assertSame(expected, world.biome(cave), () -> "the cave at " + cave);
			if (lessRain) fewer++;
			else lush++;
			var sky = new Place(cave.quartX(), QuartPos.fromBlock(MIN_Y + HEIGHT), cave.quartZ());
			assertSame(world.table.getNoiseBiome(sky.quartX(), sky.quartY(), sky.quartZ(), plain), world.biome(sky), () -> "the land over the cave at " + cave);
		}
		assertTrue(lush > 0 && fewer > 0, lush + " places keep their rain, " + fewer + " lose it");
	}

	private static String name(Holder<Biome> biome) {
		return biome.unwrapKey().orElseThrow().location().toString();
	}

	/** The registries of the game with their tags for biomes. */
	private static RegistryAccess gameRegistries() throws Exception {
		var packs = ServerPacksSource.createVanillaTrustedRepository();
		packs.reload();
		packs.setSelected(List.of("vanilla"));
		try (var resources = new MultiPackResourceManager(PackType.SERVER_DATA, packs.openAllSelected())) {
			var layers = RegistryLayer.createRegistryAccess();
			RegistryAccess.Frozen loaded = RegistryDataLoader.load(resources, layers.getAccessForLoading(RegistryLayer.WORLDGEN), RegistryDataLoader.WORLDGEN_REGISTRIES);
			Registry<Biome> biomes = loaded.registryOrThrow(Registries.BIOME);
			Map<TagKey<Biome>, List<Holder<Biome>>> tags = new HashMap<>();
			new TagLoader<Holder<Biome>>(biomes::getHolder, Registries.tagsDirPath(Registries.BIOME)).loadAndBuild(resources)
				.forEach((name, members) -> tags.put(TagKey.create(Registries.BIOME, name), List.copyOf(members)));
			biomes.bindTags(tags);
			return loaded;
		}
	}

	private static <T> void copy(HolderLookup.RegistryLookup<T> from, MappedRegistry<T> to) {
		from.listElements().forEach(holder -> to.register(holder.key(), holder.value(), RegistrationInfo.BUILT_IN));
	}

	/** One dimension as a level starts it, without the level. */
	private final class World implements AutoCloseable {
		private final MultiNoiseBiomeSource table;
		private final BiomeSource source;
		private final NoiseBasedChunkGenerator generator;
		private final RandomState state;
		private final boolean modded;
		private final Lakes lakes;
		private Map<Place, Holder<Biome>> columns;
		/** Of the same columns: the biome far below, and the cell of the tile. */
		private final Map<Place, Holder<Biome>> caves = new HashMap<>();
		private final Map<Place, Cell> cells = new HashMap<>();

		World(Preset preset, boolean modded) throws Exception {
			this(preset, modded, Level.OVERWORLD, new Lakes());
		}

		/** @param lakes null for a world without Realistic Hydrology */
		World(Preset preset, boolean modded, ResourceKey<Level> dimension, Lakes lakes) throws Exception {
			this.modded = modded;
			this.lakes = lakes;
			preset.rivers().hydrologyMode = lakes == null ? HydrologyMode.FLAT : HydrologyMode.REALISTIC;
			NoiseGeneratorSettings settings = settings();
			this.table = MultiNoiseBiomeSource.createFromList(SurfaceBiomesProbe.this.game.registryOrThrow(Registries.MULTI_NOISE_BIOME_SOURCE_PARAMETER_LIST)
				.getOrThrow(MultiNoiseBiomeSourceParameterLists.OVERWORLD).parameters());
			this.generator = new NoiseBasedChunkGenerator(this.table, Holder.direct(settings));
			this.source = modded ? this.injected() : this.table;
			var field = ChunkGenerator.class.getDeclaredField("biomeSource");
			field.setAccessible(true);
			field.set(this.generator, this.source);
			this.state = RandomState.create(settings, SurfaceBiomesProbe.this.game.lookupOrThrow(Registries.NOISE), SEED);

			BiFunction<Preset, Object, FluvialWorldBinding.Result> overlay = (world, noises) -> lakes == null ? FluvialWorldBinding.Result.NONE : new FluvialWorldBinding.Result(this.lakes,
				FluvialOverlayRegistry.global().register(this.lakes, SEED, dimension.location().toString(), world, this));
			var initialize = List.of(RandomState.class.getDeclaredMethods()).stream().filter(method -> method.getName().equals("initializeContext")).findFirst().orElseThrow();
			initialize.setAccessible(true);
			initialize.invoke(this.state, dimension, SurfaceBiomesProbe.this.game.registryOrThrow(Registries.DIMENSION_TYPE).getHolderOrThrow(BuiltinDimensionTypes.OVERWORLD),
				this.registries(preset, modded), this.source, this.table, overlay);
		}

		/** Stone up to the height of the terrain, and the climate as RTF's own router has it. */
		private static NoiseGeneratorSettings settings() {
			var dummy = NoiseGeneratorSettings.dummy();
			DensityFunction none = DensityFunctions.zero();
			DensityFunction depth = DensityFunctions.add(DensityFunctions.yClampedGradient(MIN_Y, MIN_Y + HEIGHT, 1.5, -1.5),
				DensityFunctions.add(DensityFunctions.constant(-1.00375), DensityFunctions.mul(DensityFunctions.constant(2.0),
					RTFDensityFunctions.clampToNearestUnit(new CellSampler.Marker(Field.HEIGHT), BLOCKS_PER_HEIGHT))));
			var router = new NoiseRouter(none, none, none, none, new CellSampler.Marker(Field.TEMPERATURE), new CellSampler.Marker(Field.MOISTURE),
				new CellSampler.Marker(Field.CONTINENT), new CellSampler.Marker(Field.EROSION), depth, new CellSampler.Marker(Field.WEIRDNESS), none,
				DensityFunctions.interpolated(depth), none, none, none);
			return new NoiseGeneratorSettings(NoiseSettings.create(MIN_Y, HEIGHT, 1, 2), dummy.defaultBlock(), dummy.defaultFluid(), router,
				dummy.surfaceRule(), dummy.spawnTarget(), SEA_LEVEL, false, false, false, false);
		}

		/** Another mod forces a biome onto the worn ground, and has a beach of its own. A third one has two inside others, in every second place. */
		private BiomeSource injected() {
			var program = SurfaceBiomesProbe.this;
			Set<Holder<Biome>> possible = new HashSet<>(this.table.possibleBiomes());
			possible.addAll(List.of(program.relic, program.replacement, program.inDeserts, program.inLushCaves));
			return new InjectorBiomeSource(possible, (x, y, z, sampler) -> {
				var point = sampler.sample(x, y, z);
				if (this.isForced(point)) return program.relic;
				Holder<Biome> found = this.table.getNoiseBiome(x, y, z, sampler);
				if (found.is(Biomes.BEACH)) return program.replacement;
				// Not where the table has two that fit equally well: it gives the one that its thread has found last.
				boolean inside = (x + z & 1) == 0 && point.continentalness() > BiomeHomes.LAND && point.continentalness() < Climate.quantizeCoord(0.8F);
				return inside && found.is(Biomes.DESERT) ? program.inDeserts : inside && found.is(Biomes.LUSH_CAVES) ? program.inLushCaves : found;
			});
		}

		boolean isForced(Climate.TargetPoint point) {
			return point.erosion() >= Climate.quantizeCoord(0.05F) && point.erosion() <= Climate.quantizeCoord(0.2F) && point.continentalness() >= Climate.quantizeCoord(0.03F);
		}

		private RegistryAccess registries(Preset preset, boolean modded) {
			List<Registry<?>> all = new ArrayList<>();
			SurfaceBiomesProbe.this.game.registries().forEach(entry -> all.add(entry.value()));
			var presets = new MappedRegistry<>(RTFRegistries.PRESET, Lifecycle.stable());
			presets.register(Preset.KEY, preset, RegistrationInfo.BUILT_IN);
			all.add(presets.freeze());
			var noises = new MappedRegistry<Noise>(RTFRegistries.NOISE, Lifecycle.stable());
			copy((HolderLookup.RegistryLookup<Noise>) TestContexts.noise(preset), noises);
			all.add(noises.freeze());
			var injectors = new MappedRegistry<BiomeInjector>(LithostitchedRegistries.BIOME_INJECTOR, Lifecycle.stable());
			if (modded) {
				var ground = new ParameterMap(Map.of(Either.left(BiomeInjector.ClimateParameter.EROSION), new InclusiveRange<>(0.05, 0.2),
					Either.left(BiomeInjector.ClimateParameter.CONTINENTALNESS), new InclusiveRange<>(0.03, Double.MAX_VALUE)), Optional.empty());
				injectors.register(ResourceKey.create(LithostitchedRegistries.BIOME_INJECTOR, ResourceLocation.parse("forced_mod:relic")),
					new ForcePlacement(LevelStem.OVERWORLD, SurfaceBiomesProbe.this.relic, ground), RegistrationInfo.BUILT_IN);
				// Biolith keeps them for the whole game, so the worlds after this one know of them too; no biome source has them there.
				BiomeCoordinator.OVERWORLD.addSubBiome(Biomes.DESERT, Biomes.WARPED_FOREST);
				BiomeCoordinator.OVERWORLD.addSubBiome(Biomes.LUSH_CAVES, Biomes.SOUL_SAND_VALLEY);
			}
			all.add(injectors.freeze());
			all.add(new MappedRegistry<>(LithostitchedRegistries.REGION, Lifecycle.stable()).freeze());
			return new RegistryAccess.ImmutableRegistryAccess(all).freeze();
		}

		RTFRandomState context() {
			return (RTFRandomState) (Object) this.state;
		}

		/** The same climate for the biome source alone. */
		Climate.Sampler plainSampler() {
			return this.plainSampler(this.state.router().vegetation());
		}

		Climate.Sampler plainSampler(DensityFunction humidity) {
			return this.plainSampler(humidity, this.state.router().depth());
		}

		Climate.Sampler plainSampler(DensityFunction humidity, DensityFunction depth) {
			NoiseRouter router = this.state.router();
			return new Climate.Sampler(router.temperature(), humidity, router.continents(), router.erosion(), depth, router.ridges(), List.of());
		}

		Holder<Biome> biome(Place place) {
			return this.source.getNoiseBiome(place.quartX(), place.quartY(), place.quartZ(), this.state.sampler());
		}

		void ordinaryPlannerRead() {
			var place = new Place(917, 16, 302);
			Holder<Biome> planned;
			try (var call = HydrologySearch.roadBiome()) {
				planned = this.biome(place);
			}
			assertSame(this.biome(place), planned);
		}

		void coldPlannerRead() {
			var tiles = this.context().generatorContext().cache;
			var climate = ManagedClimate.of(this.state.sampler());
			assertNotNull(climate.biomes());
			// Cross several climate belts. A whole row can have competing draws for the same height.
			for (int i = 0; i < 4096; i++) {
				int x = 128 + (i % 64) * 256, z = 1568 - (i / 64) * 256;
				var place = new Place(x >> 2, 16, z >> 2);
				Holder<Biome> planned;
				try (var call = HydrologySearch.roadBiome()) {
					var independent = climate.roadBiome(place.quartX(), place.quartY(), place.quartZ());
					if (independent == null) continue;
					planned = this.biome(place);
					assertSame(independent, planned);
				}
				assertNull(tiles.provideAtChunkIfPresent(x >> 4, z >> 4), "planner generated a tile");
				assertNotNull(HydrologySearch.roadCost(() -> this.biome(place)));
				assertNull(tiles.provideAtChunkIfPresent(x >> 4, z >> 4), "path cost generated a tile");
				assertSame(planned, this.biome(place));
				assertNotNull(tiles.provideAtChunkIfPresent(x >> 4, z >> 4), "the ordinary reader must still load its tile");
				return;
			}
			throw new AssertionError("No cold planner answer in the survey");
		}

		/** The surface of columns all over the land and the sea, one after the other: each takes a tile of its own, which is there while it is looked at. */
		Iterable<Place> places() {
			return IntStream.range(0, PLACES_PER_AXIS * PLACES_PER_AXIS)
				.mapToObj(i -> new BlockPos((i % PLACES_PER_AXIS - PLACES_PER_AXIS / 2) * BLOCKS_APART, 0, (i / PLACES_PER_AXIS - PLACES_PER_AXIS / 2) * BLOCKS_APART))
				.filter(block -> this.lakes == null || !this.lakes.owns(block.getX(), block.getZ())).map(block -> this.surface(block.getX(), block.getZ()))::iterator;
		}

		/** The same with the biome that this world gives them, worked out once, and with it what else needs their tiles. */
		Map<Place, Holder<Biome>> columns() {
			if (this.columns == null) {
				this.columns = new LinkedHashMap<>();
				var surface = SurfaceBiomes.of(this.state);
				var map = this.context().generatorContext().lookup.getHeightmap();
				Snapshot snapshot = surface.snapshot();
				var original = new LandChoice(snapshot.land(), snapshot.settings(), snapshot.mountainUsagePerMille(), snapshot.volcanoUsagePerMille(),
					SurfaceBiomesProbe.this.biomes.asLookup());
				assertNull(ManagedClimate.of(this.state.sampler()).place().sites());
				for (Place column : this.places()) {
					this.columns.put(column, this.biome(column));
					this.caves.put(column, this.caveBelow(column));
					var cell = new Cell();
					this.context().generatorContext().lookup.applyCell(cell, QuartPos.toBlock(column.quartX()), QuartPos.toBlock(column.quartZ()), true, true);
					this.cells.put(column, cell);
					var point = FluvialMarks.landClimate(cell, map);
					float formation = Field.FORMATION.read(cell, map), warmth = Field.WARMTH.read(cell, map);
					var base = original.site(point, Field.LAND.read(cell, map) * snapshot.terrainHeightBlocks() - (snapshot.seaLevel() - 1), formation, warmth);
					var expected = base.land() ? original.biome(base, cell.macroBiomeId, cell.biomeRegionId, formation, warmth) : base.game();
					assertSame(expected, surface.surfaceBiome(cell, map, QuartPos.toBlock(column.quartX()), QuartPos.toBlock(column.quartZ()),
						this.lakes != null, (x, z) -> { throw new AssertionError("off read a neighbour"); }), column::toString);
				}
			}
			return this.columns;
		}

		Holder<Biome> caveBelow(Place column) {
			return this.biome(new Place(column.quartX(), column.quartY() - QuartPos.fromBlock(CAVE_BLOCKS), column.quartZ()));
		}

		private Place surface(int blockX, int blockZ) {
			double height = this.context().wrap(new CellSampler.Marker(Field.HEIGHT)).compute(new DensityFunction.SinglePointContext(blockX, 0, blockZ));
			return new Place(QuartPos.fromBlock(blockX), QuartPos.fromBlock((int) (height * BLOCKS_PER_HEIGHT)), QuartPos.fromBlock(blockZ));
		}

		/** Of these columns the land, with what the other mods have placed on it. */
		List<Place> land() {
			SurfaceBiomes shared = SurfaceBiomes.of(this.state);
			var placed = Set.of(SurfaceBiomesProbe.this.relic, SurfaceBiomesProbe.this.inDeserts);
			return this.columns().entrySet().stream().filter(column -> shared.isLand(column.getValue()) || placed.contains(column.getValue())).map(Map.Entry::getKey).toList();
		}

		/** One at a beach, one on a river, one on its bank, one inland and one with a lake. */
		List<ChunkPos> differentChunks() {
			ChunkPos river = this.chunkAt(biome -> biome.is(Biomes.RIVER));
			return List.of(this.chunkAt(biome -> biome.is(Biomes.BEACH)), river, this.bankEastOf(river), this.chunkAt(SurfaceBiomes.of(this.state)::isLand),
				new ChunkPos(new BlockPos(Lakes.centre(0), 0, Lakes.centre(0))));
		}

		/** The first chunk with land at one end of its northern edge only. */
		private ChunkPos bankEastOf(ChunkPos water) {
			SurfaceBiomes shared = SurfaceBiomes.of(this.state);
			for (int x = water.x; x < water.x + 256; x++) {
				var chunk = new ChunkPos(x, water.z);
				boolean west = shared.isLand(this.biome(this.surface(chunk.getMinBlockX(), chunk.getMinBlockZ())));
				boolean east = shared.isLand(this.biome(this.surface(chunk.getMinBlockX() + QuartPos.toBlock(3), chunk.getMinBlockZ())));
				if (west != east) return chunk;
			}
			throw new AssertionError("no bank east of " + water);
		}

		private ChunkPos chunkAt(Predicate<Holder<Biome>> biome) {
			Place place = this.first(biome);
			return new ChunkPos(QuartPos.toSection(place.quartX()), QuartPos.toSection(place.quartZ()));
		}

		Place first(Predicate<Holder<Biome>> biome) {
			return this.columns().entrySet().stream().filter(column -> biome.test(column.getValue())).map(Map.Entry::getKey).findFirst().orElseThrow();
		}

		ChunkAccess chunkWithBiomes(ChunkPos position) {
			var chunk = new ProtoChunk(position, UpgradeData.EMPTY, LevelHeightAccessor.create(MIN_Y, HEIGHT), SurfaceBiomesProbe.this.biomes, null);
			var withoutStructures = new StructureManager(null, new WorldOptions(SEED, true, false), null) {
				@Override
				public List<StructureStart> startsForStructure(ChunkPos where, Predicate<Structure> wanted) {
					return List.of();
				}
			};
			this.generator.createBiomes(this.state, Blender.empty(), withoutStructures, chunk).join();
			chunk.setPersistedStatus(ChunkStatus.BIOMES);
			return chunk;
		}

		@Override
		public void close() {
			this.context().closeGeneratorContext();
		}
	}

	/**
	 * Round lakes above the sea in one strip of the world. Its rows from half of {@link #PER_AXIS} on are flat land just above the sea, with a
	 * stream of five blocks beside each lake.
	 */
	private static class Lakes implements FluvialOverlay {
		static final int WATER_Y = 110, PER_AXIS = 40, LOW_ROWS = 8;
		/** Beside the middle of a lake: a column at its shore, and one in the stream. */
		static final int RIM = 56, STREAM = 68;
		private static final int SPACING = 512, RADIUS = 60, INTERIOR = 50, STREAM_WIDTH = 5;
		private volatile LandTemperature land;

		private static boolean isLow(float z) {
			return z >= PER_AXIS / 2 * SPACING;
		}

		/** In one row the bed is as low as wet ground and the banks are not, in the next the other way round. */
		static int lowWaterY(float z) {
			return SEA_LEVEL - 1 + (Math.floorDiv((int) z, SPACING) % 2 == 0 ? 4 : 1);
		}

		static float lowGround(float z) {
			return (lowWaterY(z) + 1.5F) / BLOCKS_PER_HEIGHT;
		}

		static float lowBed(float z) {
			return (lowWaterY(z) - 1.5F) / BLOCKS_PER_HEIGHT;
		}

		private static boolean isStream(float x) {
			return Math.abs(x - centre(Math.floorDiv((int) x, SPACING)) - STREAM) <= STREAM_WIDTH / 2;
		}

		/** The middle of a lake along one axis. */
		static int centre(int number) {
			return number * SPACING + SPACING / 2;
		}

		private static boolean isIn(float x, float z, int radius) {
			float dx = x - centre(Math.floorDiv((int) x, SPACING)), dz = z - centre(Math.floorDiv((int) z, SPACING));
			return dx * dx + dz * dz < radius * radius;
		}

		@Override
		public boolean owns(float x, float z) {
			return x >= 0 && x < PER_AXIS * SPACING;
		}

		@Override
		public void mark(Cell cell, float x, float z) {
			if (isIn(x, z, RADIUS)) FluvialMarks.lake(cell, isIn(x, z, INTERIOR), ((isLow(z) ? lowWaterY(z) : WATER_Y) + 0.5F) / BLOCKS_PER_HEIGHT);
			else if (isLow(z) && isStream(x)) FluvialMarks.channel(cell, STREAM_WIDTH);
		}

		@Override
		public boolean compose(Cell cell, float x, float z) {
			if (isLow(z)) {
				boolean water = isIn(x, z, RADIUS) || isStream(x);
				cell.height = water ? lowBed(z) : lowGround(z);
				cell.fluvialWaterLevel = water ? (lowWaterY(z) + 0.5F) / BLOCKS_PER_HEIGHT : 0;
				return true;
			}
			if (!isIn(x, z, RADIUS)) return false;
			cell.height = (WATER_Y - 5.5F) / BLOCKS_PER_HEIGHT;
			return true;
		}

		@Override
		public boolean intersects(float minX, float minZ, float maxX, float maxZ) {
			return true;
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

	/** The same for generation, but for a search nothing is decided yet. */
	private static final class UndecidedLakes extends Lakes implements FluvialOverlay.Lazy {
		@Override
		public boolean ready(int minX, int minZ, int maxX, int maxZ) {
			return false;
		}

		@Override
		public void request(int minX, int minZ, int maxX, int maxZ, Priority priority) {
			throw new AssertionError("nobody may ask for hydrology here");
		}

		@Override
		public void requireSearchReady(int x, int z) {
			throw HydrologySearch.unavailable();
		}
	}
}
