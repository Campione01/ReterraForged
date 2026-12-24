package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;

import net.minecraft.core.BlockPos;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.IslandGenerationMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.Presets;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.IslandDomainResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;

/**
 * The spawn landmass is the first landmass the preparation itself picks for the search centre, with or without snapping. The witness
 * moves off its islets to a landmass of at least 1 km2 in both modes; -7331514323601799245 moves off a 0.89 km2 island with LEGACY
 * islands and keeps its 6.9 km2 one with ENHANCED. A three-island request searches the selected spawn's coast for up to two
 * eligible neighbors. 5870628107439205617 (LEGACY) moves off a 0.06 km2 islet on the reference terrain and on K3.
 */
class SpawnIslandTest {
	private static final long WITNESS = -1371640137L;
	private static final long BELOW_ONE_KM2 = -7331514323601799245L;
	private static final long MOVES = 5870628107439205617L;
	// The reference terrain's cohort under bounded nearest-coast discovery.
	private static final List<String> OWNER_MOVED = List.of("a21dce14a9f859377d90c1aeafb9f994");

	@BeforeAll
	static void bootstrapMinecraft() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void theSpawnLandmassIsThePreparationsFirstLandmassInBothIslandModes() throws Exception {
		for (long seed : new long[] { WITNESS, BELOW_ONE_KM2 }) for (IslandGenerationMode mode : IslandGenerationMode.values()) {
			Preset preset = ownerTerrain(mode);
			var noises = TestContexts.noise(preset);
			var context = GeneratorContext.makeUncached(preset, noises, (int) seed, 3, 0, 2, null);
			try {
				var heightmap = context.generator.getHeightmap();
				var sampler = TerrainSurfaceSampler.heightmap(heightmap);
				BlockPos center = preset.world().properties.spawnType.getSearchCenter(context);
				var fingerprint = IslandDomainFingerprint.from(preset);
				var preparation = new LandmassPreparation(preset, noises, seed);
				var discovery = PreparationDomains.discoverCanonical(heightmap, sampler, center, null, seed, fingerprint,
					preparation, preset.fluvialErosion().quality, 1, () -> false);
				String expected = discovery.plans().getFirst().descriptor().id().value();
				String arm = seed + " " + mode;
				var island = new SpawnIsland(sampler, seed, fingerprint, center).islandId();
				assertNotNull(island, arm);
				assertEquals(expected, island, arm);
				// Over the preparation's own topology the spawn finds the landmass the preparation resolved and floods nothing.
				long built = preparation.topology().geodesicStats().buildCount();
				var shared = new SpawnIsland(sampler, seed, fingerprint, center, preparation.topology());
				assertEquals(expected, shared.islandId(), arm);
				assertEquals(built, preparation.topology().geodesicStats().buildCount(), arm + ": the spawn resolved the landmass again");
			} finally {
				context.close();
			}
		}
	}

	@Test
	void aMovedWorldComputesItsOtherIslandsAroundTheLandmassItStartsOn() throws Exception {
		assertEquals(OWNER_MOVED, movedIslands(ownerTerrain(IslandGenerationMode.LEGACY), MOVES), "owner");
		movedIslands(k3(IslandGenerationMode.LEGACY), MOVES);
	}

	@Test
	void aWorldThatKeepsItsLandmassKeepsItsIslands() throws Exception {
		// The centre on the reference terrain's moved landmass: a world that starts there without moving, as d4dae8a discovered it.
		Preset preset = ownerTerrain(IslandGenerationMode.LEGACY);
		var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), (int) MOVES, 3, 0, 2, null);
		try {
			assertEquals(OWNER_MOVED, islands(preset, context, MOVES, new BlockPos(-39168, 0, -32256)));
		} finally {
			context.close();
		}
	}

	// Both entrances to the selected spawn landmass must produce the same bounded coastal search.
	private static List<String> movedIslands(Preset preset, long seed) throws Exception {
		var noises = TestContexts.noise(preset);
		var context = GeneratorContext.makeUncached(preset, noises, (int) seed, 3, 0, 2, null);
		try {
			var sampler = TerrainSurfaceSampler.heightmap(context.generator.getHeightmap());
			BlockPos center = preset.world().properties.spawnType.getSearchCenter(context);
			var fingerprint = IslandDomainFingerprint.from(preset);
			var discovery = discover(preset, context, seed, center);
			List<String> moved = ids(discovery);
			var spawn = new SpawnIsland(sampler, seed, fingerprint, center);
			assertEquals(spawn.islandId(), moved.getFirst(), "the first island is the one the world starts on");
			SpawnIsland.Owners owners = SpawnIsland.resolving(new CanonicalLandmassResolver().scope(IslandDomainResolver.Request.create(seed, fingerprint,
				center.getX(), center.getZ(), sampler)));
			var sample = new TerrainSurfaceSampler.Sample();
			sampler.sample(center.getX(), center.getZ(), sample);
			String today = sample.land() ? owners.ofLand(center.getX(), center.getZ()) : SpawnIsland.Owners.NONE;
			if (SpawnIsland.Owners.NONE.equals(today)) {
				BlockPos at = PreparationDomains.anchor(center, sampler, CanonicalLandmassResolver.COARSE_SPACING, 64, () -> false);
				today = owners.ofLand(at.getX(), at.getZ());
			}
			assertNotEquals(today, moved.getFirst(), "the world moves off its earlier first landmass");
			var centered = discover(preset, context, seed, spawn.anchor());
			assertEquals(ids(centered), moved, "neighbors lie around the landmass the world starts on");
			assertEquals(centered.neighborDiscoveryComplete(), discovery.neighborDiscoveryComplete());
			assertTrue(moved.size() <= 3);
			assertEquals(moved.size(), moved.stream().distinct().count());
			var shore = new ShorelineIndex(discovery.plans().getFirst().descriptor().coastline());
			long previous = -1;
			for (var plan : discovery.plans().subList(1, discovery.plans().size())) {
				var descriptor = plan.descriptor();
				assertTrue(descriptor.hasGuardedOutlets());
				long distance = shore.distanceSquared(descriptor.coastline(), Long.MAX_VALUE);
				assertTrue(distance >= previous && distance <= 1024L * 1024L);
				previous = distance;
			}
			return moved;
		} finally {
			context.close();
		}
	}

	private static List<String> islands(Preset preset, GeneratorContext context, long seed, BlockPos center) throws Exception {
		return ids(discover(preset, context, seed, center));
	}

	private static List<String> ids(PreparationDomains.CanonicalDiscovery discovery) {
		return discovery.plans().stream().map(plan -> plan.descriptor().id().value()).toList();
	}

	private static PreparationDomains.CanonicalDiscovery discover(Preset preset, GeneratorContext context, long seed, BlockPos center) throws Exception {
		var heightmap = context.generator.getHeightmap();
		return PreparationDomains.discoverCanonical(heightmap, TerrainSurfaceSampler.heightmap(heightmap), center, null, seed,
			IslandDomainFingerprint.from(preset), new LandmassPreparation(preset, TestContexts.noise(preset), seed), preset.fluvialErosion().quality, 3, () -> false);
	}

	// The K3 preset (gates/islands-d240-k3.json), REALISTIC.
	private static Preset k3(IslandGenerationMode mode) throws Exception {
		Preset preset;
		try (var input = SpawnIslandTest.class.getResourceAsStream("/gates/islands-d240-k3.json")) {
			preset = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, JsonParser.parseReader(new InputStreamReader(input, StandardCharsets.UTF_8))).getOrThrow();
		}
		preset.island().generationMode = mode;
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		return preset;
	}

	private static Preset ownerTerrain(IslandGenerationMode mode) throws Exception {
		var json = Preset.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, Presets.makeRTFDefault()).getOrThrow().getAsJsonObject();
		try (var input = SpawnIslandTest.class.getResourceAsStream("/gates/islands-d207-terrain.json")) {
			var terrain = JsonParser.parseReader(new InputStreamReader(input, StandardCharsets.UTF_8)).getAsJsonObject();
			terrain.entrySet().forEach(field -> json.add(field.getKey(), field.getValue()));
		}
		Preset preset = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, json).getOrThrow();
		preset.island().generationMode = mode;
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		return preset;
	}
}
