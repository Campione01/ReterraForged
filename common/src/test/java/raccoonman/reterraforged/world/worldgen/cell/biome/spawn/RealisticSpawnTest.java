package raccoonman.reterraforged.world.worldgen.cell.biome.spawn;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.levelgen.DensityFunctions;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.IslandGenerationMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.Presets;
import raccoonman.reterraforged.data.worldgen.preset.settings.SpawnType;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.biome.RTFClimateSampler;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler.Field;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.SpawnIsland;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.CanonicalLandmassSource;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassSource;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LazyFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LocalSeaRules;
import raccoonman.reterraforged.world.worldgen.structure.StrongholdRingLookup;

/**
 * The initial spawn of a REALISTIC world lands on a dry column of the landmass its landscape was computed for. Seed -1371640137 on the
 * reference terrain searches from a continent centre in open sea: the climate search stops offshore, where no column of the vanilla
 * 11 x 11 chunk spiral is dry. The landmass at the preparation's anchor is an islet (LEGACY 0.24 km2, 216 blocks from the found
 * spawn; ENHANCED 0.12 km2), so a new world computes and spawns on the first landmass of at least 1 km2 on the anchor's rings; a
 * world whose store was seeded with the islet keeps it.
 */
class RealisticSpawnTest {
	private static final long WITNESS = -1371640137L;
	/** The LEGACY islet the preparation seeded before the 1 km2 rule, at its anchor. */
	private static final String ISLET = "895afc2eb56b42050634385ee26be055";
	private static final BlockPos ISLET_ANCHOR = new BlockPos(-27904, 0, 5376);

	@BeforeAll
	static void bootstrapMinecraft() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void theWitnessSpawnsOnTheIslandItsLegacyLandscapeWasComputedFor() throws Exception {
		Placed placed = place(IslandGenerationMode.LEGACY, true);
		assertEquals(new BlockPos(-29696, 0, 2816), placed.island.anchor(), "the preparation's island");
		assertNotNull(placed.column, "a dry column of the vanilla spiral");
		assertTrue(placed.onIsland, "on the computed island: " + placed.column);
	}

	@Test
	void theWitnessSpawnsOnTheIslandItsEnhancedLandscapeWasComputedFor() throws Exception {
		Placed placed = place(IslandGenerationMode.ENHANCED, true);
		assertEquals(new BlockPos(-15104, 0, 5888), placed.island.anchor(), "the preparation's island");
		assertNotNull(placed.column, "a dry column of the vanilla spiral");
		assertTrue(placed.onIsland, "on the computed island: " + placed.column);
	}

	@Test
	void aStoreSeededWithTheIsletKeepsItsSpawnThere() throws Exception {
		Placed placed = place(IslandGenerationMode.LEGACY, true, ISLET);
		assertEquals(ISLET, placed.island.islandId());
		assertEquals(ISLET_ANCHOR, placed.island.anchor(), "the islet at the preparation's anchor");
		assertNotNull(placed.column, "a dry column of the vanilla spiral");
		assertTrue(placed.onIsland, "on the seeded islet: " + placed.column);
		assertNotEquals(place(IslandGenerationMode.LEGACY, true).island.islandId(), ISLET, "a store-less world picks another landmass");
	}

	@Test
	void theSpawnSearchWaitsForNoLandmass() throws Exception {
		Preset preset = ownerTerrain(IslandGenerationMode.LEGACY);
		var noises = TestContexts.noise(preset);
		var plain = GeneratorContext.makeCached(preset, noises, (int) WITNESS, 3, 2, false, null);
		var source = new CanonicalLandmassSource(preset, noises, WITNESS);
		var computed = new AtomicInteger();
		var overlay = new LazyFluvialOverlay(source.bitmap(), recording(source, computed), LocalSeaRules.PROVISIONAL, (int) plain.levels.worldHeight, 1);
		var world = GeneratorContext.makeCached(preset, noises, (int) WITNESS, 3, 2, false, overlay);
		// As MixinRandomState binds a REALISTIC world's lookup.
		world.lookup = new StrongholdRingLookup(world);
		try {
			BlockPos center = preset.world().properties.spawnType.getSearchCenter(world);
			var island = SpawnIsland.of(world, WITNESS, center);
			BlockPos origin = SpawnFinderFix.penaltyOrigin(preset, center);
			// Scope the whole climate invocation, including samplers with wrapped density functions;
			// the sampler itself does not need a SpawnLand attached to get the cheap path.
			BlockPos found = StrongholdRingLookup.fromTerrain(world.lookup,
				() -> new SpawnFinderFix(center, origin, climate(world)).result.location());
			assertEquals(0, computed.get(), "the spawn search asked for a landmass on the server thread");
			BlockPos spawn = island.settle(found);
			assertEquals(island.settle(new SpawnFinderFix(center, origin, climate(plain)).result.location()), spawn, "the spawn of RTF's own terrain");
		} finally {
			world.close();
			plain.close();
			overlay.close();
			source.close();
			CellSampler.clearThreadLocalCache();
		}
	}

	@Test
	void onlyARealisticWorldWithASearchedSpawnIsSettled() {
		for (SpawnType type : SpawnType.values()) {
			for (HydrologyMode mode : HydrologyMode.values()) {
				Preset preset = TestContexts.preset().copy();
				preset.world().properties.spawnType = type;
				preset.rivers().hydrologyMode = mode;
				assertEquals(mode == HydrologyMode.REALISTIC && type != SpawnType.USER_SELECTED, SpawnFinderFix.settlesOnLandscape(preset), type + " " + mode);
			}
		}
	}

	@Test
	void withoutASpawnLandTheSearchIsUnchanged() {
		BlockPos center = new BlockPos(20000, 0, 16000);
		SpawnFinderFix.ClimateFitness patchy = (x, z) -> Math.floorMod((x >> 6) * 73856093L ^ (z >> 6) * 19349663L, 400_000_000L);
		var plain = new SpawnFinderFix(center, BlockPos.ZERO, patchy).result;
		var unsettled = new SpawnFinderFix(center, BlockPos.ZERO, patchy, null).result;
		var kept = new SpawnFinderFix(center, BlockPos.ZERO, patchy, found -> found).result;
		assertEquals(plain, unsettled);
		assertEquals(plain, kept);
		var moved = new SpawnFinderFix(center, BlockPos.ZERO, patchy, found -> found.offset(5, 0, 7)).result;
		assertEquals(plain.location().offset(5, 0, 7), moved.location());
		assertEquals(plain.fitness(), moved.fitness());
	}

	@Test
	void theWitnessSearchAloneStaysInTheSea() throws Exception {
		Preset preset = ownerTerrain(IslandGenerationMode.LEGACY);
		var context = GeneratorContext.makeCached(preset, TestContexts.noise(preset), (int) WITNESS, 3, 2, false, null);
		try {
			BlockPos center = preset.world().properties.spawnType.getSearchCenter(context);
			var found = new SpawnFinderFix(center, SpawnFinderFix.penaltyOrigin(preset, center), climate(context)).result.location();
			var island = island(context, preset, center);
			assertNull(island.firstDryColumn(found, 5), "the searched spawn " + found + " has a dry column within the vanilla spiral");
			assertFalse(island.onIsland(found.getX(), found.getZ()));
		} finally {
			context.close();
			CellSampler.clearThreadLocalCache();
		}
	}

	@Test
	void theWorldsLandmassSourceAndAResolverPlaceTheWitnessAlike() throws Exception {
		for (IslandGenerationMode mode : IslandGenerationMode.values()) {
			Placed world = place(mode, true), resolver = place(mode, false);
			assertEquals(resolver.island.islandId(), world.island.islandId(), mode.name());
			assertEquals(resolver.island.anchor(), world.island.anchor(), mode.name());
			assertEquals(resolver.column, world.column, mode.name());
		}
	}

	@Test
	void aRealisticWorldsSpawnResolvesItsLandmassInTheWorldsOwnSource() throws Exception {
		Preset preset = ownerTerrain(IslandGenerationMode.LEGACY);
		var noises = TestContexts.noise(preset);
		var plain = GeneratorContext.makeUncached(preset, noises, (int) WITNESS, 3, 0, 2, null);
		int units = (int) plain.levels.worldHeight;
		plain.close();
		var source = new CanonicalLandmassSource(preset, noises, WITNESS);
		var overlay = new LazyFluvialOverlay(source.bitmap(), source, LocalSeaRules.PROVISIONAL, units, 1);
		var context = GeneratorContext.makeCached(preset, noises, (int) WITNESS, 3, 2, false, overlay);
		try {
			BlockPos center = preset.world().properties.spawnType.getSearchCenter(context);
			var island = SpawnIsland.of(context, WITNESS, center);
			long before = source.geodesicBuilds();
			assertEquals(new BlockPos(-29696, 0, 2816), island.anchor());
			long built = source.geodesicBuilds();
			assertTrue(built > before, "the spawn landmass was resolved outside the world's source");
			assertEquals(island.islandId(), source.landOwner(island.anchor().getX(), island.anchor().getZ()));
			assertEquals(built, source.geodesicBuilds(), "the world resolved the spawn landmass again");
		} finally {
			context.close();
			overlay.close();
			source.close();
			CellSampler.clearThreadLocalCache();
		}
	}

	@Test
	void theSpawnLandIsReleasedOnceTaken() {
		var sampler = new RTFClimateSampler() {
			RTFClimateSampler.SpawnLand land;
			@Override public void setSpawnSearchCenter(BlockPos center) { }
			@Override public BlockPos getSpawnSearchCenter() { return BlockPos.ZERO; }
			@Override public void setSpawnLand(RTFClimateSampler.SpawnLand land) { this.land = land; }
			@Override public RTFClimateSampler.SpawnLand getSpawnLand() { return this.land; }
		};
		RTFClimateSampler.SpawnLand land = found -> found;
		sampler.setSpawnLand(land);
		assertSame(land, SpawnFinderFix.takeSpawnLand(sampler));
		assertNull(sampler.getSpawnLand(), "the sampler still holds the spawn land after the initial spawn");
		assertNull(SpawnFinderFix.takeSpawnLand(sampler));
	}

	private record Placed(SpawnIsland island, BlockPos column, boolean onIsland) {}

	private static Placed place(IslandGenerationMode mode, boolean worldSource) throws Exception {
		return place(mode, worldSource, null);
	}

	private static Placed place(IslandGenerationMode mode, boolean worldSource, String seeded) throws Exception {
		Preset preset = ownerTerrain(mode);
		assertTrue(SpawnFinderFix.settlesOnLandscape(preset));
		var context = GeneratorContext.makeCached(preset, TestContexts.noise(preset), (int) WITNESS, 3, 2, false, null);
		try {
			BlockPos center = preset.world().properties.spawnType.getSearchCenter(context);
			assertEquals(new BlockPos(-26896, 0, 5410), center);
			var source = worldSource ? new CanonicalLandmassSource(preset, TestContexts.noise(preset), WITNESS) : null;
			try {
				var island = source != null ? new SpawnIsland(TerrainSurfaceSampler.heightmap(context.generator.getHeightmap()), center, source, seeded) : island(context, preset, center);
				var found = new SpawnFinderFix(center, SpawnFinderFix.penaltyOrigin(preset, center), climate(context), island).result.location();
				BlockPos column = island.firstDryColumn(found, 5);
				// Resolved while the source is open, whatever the settle asked of it.
				island.anchor();
				return new Placed(island, column, column != null && island.onIsland(column.getX(), column.getZ()));
			} finally {
				if (source != null) source.close();
			}
		} finally {
			context.close();
			CellSampler.clearThreadLocalCache();
		}
	}

	// The world's source, its solves only counted: each is refused at once, so the landmass keeps RTF's rivers.
	private static LandmassSource recording(CanonicalLandmassSource source, AtomicInteger computed) {
		return new LandmassSource() {
			@Override public List<Plan> locate(int gridX, int gridZ) { return source.locate(gridX, gridZ); }
			@Override public boolean supportsCellDiscovery() { return source.supportsCellDiscovery(); }
			@Override public int discoveryCellSize() { return source.discoveryCellSize(); }
			@Override public CellDiscovery discoverCell(int cellX, int cellZ, int reach) { return source.discoverCell(cellX, cellZ, reach); }
			@Override public Outcome compute(Plan plan, Work work) {
				computed.incrementAndGet();
				return new Refused("COUNTED", "a solve the spawn search asked for");
			}
		};
	}

	private static SpawnIsland island(GeneratorContext context, Preset preset, BlockPos center) {
		return new SpawnIsland(TerrainSurfaceSampler.heightmap(context.generator.getHeightmap()), WITNESS, IslandDomainFingerprint.from(preset), center);
	}

	// The world's climate sampler: RTF's cell fields through the context's lookup, the spawn type's targets.
	private static SpawnFinderFix.ClimateFitness climate(GeneratorContext context) {
		List<Climate.ParameterPoint> points = context.preset.world().properties.spawnType.getParameterPoints();
		var sampler = new Climate.Sampler(new CellSampler(() -> context.lookup, Field.TEMPERATURE), new CellSampler(() -> context.lookup, Field.MOISTURE),
			new CellSampler(() -> context.lookup, Field.CONTINENT), new CellSampler(() -> context.lookup, Field.EROSION), DensityFunctions.zero(),
			new CellSampler(() -> context.lookup, Field.WEIRDNESS), points);
		return (x, z) -> SpawnFinderFix.climateFitness(points, sampler, x, z);
	}

	// The reference world, terrain and island settings (gates/islands-d207-terrain.json) over the default preset, REALISTIC.
	private static Preset ownerTerrain(IslandGenerationMode mode) throws Exception {
		var json = Preset.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, Presets.makeRTFDefault()).getOrThrow().getAsJsonObject();
		try (var input = RealisticSpawnTest.class.getResourceAsStream("/gates/islands-d207-terrain.json")) {
			var terrain = JsonParser.parseReader(new InputStreamReader(input, StandardCharsets.UTF_8)).getAsJsonObject();
			terrain.entrySet().forEach(field -> json.add(field.getKey(), field.getValue()));
		}
		Preset preset = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, json).getOrThrow();
		preset.island().generationMode = mode;
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		return preset;
	}
}
