package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.data.worldgen.preset.settings.ContinentType;
import raccoonman.reterraforged.data.worldgen.preset.settings.IslandGenerationMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialPreparationOptions;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialWorldPolicy;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.continent.Continent;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialTransportTestBootstrap;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationDispatch.DeferredIsland;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationDispatch.StopReason;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationProgress.Stage;
import raccoonman.reterraforged.world.worldgen.util.PosUtil;

class FluvialPreparationDispatchTest {
	private static final long SEED = 0x7a11_0000_0000_002aL;
	private static final long HEAP = 2L << 30;

	@BeforeAll
	static void bootstrap() {
		FluvialTransportTestBootstrap.bootstrap();
	}

	@Test
	void spawnFirstKeepsTheExactEagerPrimaryAndRestoresItsOwnReceipt(@TempDir Path directory) throws Exception {
		var preset = preset();
		var noises = TestContexts.noise(preset);
		var store = FluvialPreparationServiceTest.store(directory.resolve("cache/reterraforged/hydrology-preview"));
		var centers = GeneratorContext.makeUncached(preset, noises, (int) SEED, 3, 0, 2, null);
		try {
			var land = islands(centers.generator.getHeightmap().continent());
			var service = CanonicalWorldFixture.service(store, 1, () -> HEAP, land, new AtomicInteger());
			var eager = service.prepare(new FluvialPreparationRequest(preset, noises, SEED, null), () -> false, ignored -> {});
			assertEquals(new FluvialPreparationDispatch(2, 2, 0, StopReason.COMPLETED, List.of()), eager.dispatch());
			var storedNeighbor = eager.manifest().island(1);
			var neighbor = eager.canonicalLandmasses().get(storedNeighbor.domainId()).descriptor();

			service.computeForTest((plan, ordinal) -> fail("spawn-first must reuse the verified primary member and defer all other members"));
			var request = new FluvialPreparationRequest(preset, noises, SEED);
			var spawn = service.prepare(request, () -> false, ignored -> {});
			assertEquals(eager.manifest().island(0), spawn.manifest().island(0));
			assertEquals(eager.islands().getFirst().storedFormHash(), spawn.islands().getFirst().storedFormHash());
			assertEquals(new FluvialPreparationDispatch(2, 1, 0, StopReason.DEFERRED_TO_EXPLORATION,
				List.of(new DeferredIsland(neighbor.id().value(), neighbor.canonicalAnchorX(), neighbor.canonicalAnchorZ(), FluvialQuality.DRAFT))),
				spawn.dispatch());

			var reopened = new FluvialPreparationService(store, 1, () -> HEAP,
				(settings, lookup, seed) -> fail("the exact request must restore its receipt before opening a terrain context"));
			var restored = reopened.prepare(request, () -> false, ignored -> {});
			assertEquals(spawn.manifestKey(), restored.manifestKey());
			assertEquals(spawn.dispatch(), restored.dispatch());

			preset.fluvialErosion().worldPolicy = FluvialWorldPolicy.PRECOMPUTED_SET_ONLY;
			var fixed = service.prepare(new FluvialPreparationRequest(preset, noises, SEED), () -> false, ignored -> {});
			assertEquals(eager.manifestKey(), fixed.manifestKey());
			assertEquals(eager.dispatch(), fixed.dispatch());
		} finally {
			centers.close();
		}
	}

	@Test
	void budgetStopsBeforeTheNextNeighborAndLeavesThePrimaryFullyVerified(@TempDir Path directory) throws Exception {
		var preset = preset();
		var noises = TestContexts.noise(preset);
		var store = FluvialPreparationServiceTest.store(directory.resolve("cache/reterraforged/hydrology-preview"));
		var centers = GeneratorContext.makeUncached(preset, noises, (int) SEED, 3, 0, 2, null);
		try {
			var land = islands(centers.generator.getHeightmap().continent());
			var clock = new AtomicLong();
			var contexts = new AtomicInteger();
			var service = new FluvialPreparationService(store, 1, () -> HEAP,
				(settings, lookup, seed) -> CanonicalWorldFixture.context(settings, seed, land, contexts), clock::get);
			var attempted = new ArrayList<String>();
			service.computeForTest((plan, ordinal) -> {
				attempted.add(plan.descriptor().id().value());
				// Simulate a budget that expired while the primary was still computing.
				clock.set(TimeUnit.SECONDS.toNanos(1));
				return null;
			});
			var request = new FluvialPreparationRequest(preset, noises, SEED, null, new FluvialPreparationOptions(1));
			var events = new ArrayList<FluvialPreparationProgress>();
			var timed = service.prepare(request, () -> false, events::add);
			assertEquals(List.of(timed.manifest().island(0).domainId()), attempted);
			assertEquals(1, timed.dispatch().timeBudgetSeconds());
			assertEquals(StopReason.TIME_BUDGET_EXHAUSTED, timed.dispatch().stopReason());
			assertEquals(1, timed.dispatch().deferredIslands().size());
			assertTrue(events.stream().anyMatch(event -> event.stage() == Stage.VERIFYING && event.stageProgress() == 1.0));
			assertEquals(Stage.READY, events.getLast().stage());

			int closed = contexts.get();
			var restored = service.prepare(request, () -> false, ignored -> {});
			assertEquals(timed.dispatch(), restored.dispatch());
			assertEquals(closed, contexts.get(), "the checked smaller result belongs to the same timed request");

			var eager = service.prepare(new FluvialPreparationRequest(preset, noises, SEED, null), () -> false, ignored -> {});
			assertEquals(2, eager.manifest().islandCount());
			assertEquals(timed.manifest().island(0), eager.manifest().island(0));
			assertEquals(timed.dispatch().deferredIslands().getFirst().domainId(), eager.manifest().island(1).domainId());
		} finally {
			centers.close();
		}
	}

	@Test
	void namedSeedsKeepSpawnAndRankedIdentitiesAtBothIslandModes(@TempDir Path directory) throws Exception {
		for (long seed : new long[] {-39796458L, 42L, 0L}) {
			for (var mode : IslandGenerationMode.values()) {
				var preset = preset();
				preset.island().generationMode = mode;
				var noises = TestContexts.noise(preset);
				Path caseRoot = directory.resolve(seed + "-" + mode.name());
				var centers = GeneratorContext.makeUncached(preset, noises, (int) seed, 3, 0, 2, null);
				try {
					var terrain = islands(centers.generator.getHeightmap().continent());
					var eagerService = CanonicalWorldFixture.service(FluvialPreparationServiceTest.store(caseRoot.resolve("eager")),
						1, () -> HEAP, terrain, new AtomicInteger());
					var spawnService = CanonicalWorldFixture.service(FluvialPreparationServiceTest.store(caseRoot.resolve("spawn")),
						1, () -> HEAP, terrain, new AtomicInteger());
					var eager = eagerService.prepare(new FluvialPreparationRequest(preset, noises, seed, null), () -> false, ignored -> {});
					var spawn = spawnService.prepare(new FluvialPreparationRequest(preset, noises, seed), () -> false, ignored -> {});
					assertEquals(eager.manifest().island(0), spawn.manifest().island(0), caseRoot.toString());
					var primaryId = eager.manifest().island(0).domainId();
					var primary = eager.canonicalLandmasses().get(primaryId);
					assertEquals(primary.descriptor().contentHash(), spawn.canonicalLandmasses().get(primaryId).descriptor().contentHash());
					assertEquals(primary.geometryKeys(), spawn.canonicalLandmasses().get(primaryId).geometryKeys());
					assertEquals(eager.islands().getFirst().storedFormHash(), spawn.islands().getFirst().storedFormHash());
					var deferred = spawn.dispatch().deferredIslands().stream().map(DeferredIsland::domainId).toList();
					assertEquals(java.util.Arrays.stream(eager.manifest().islands()).skip(1).map(island -> island.domainId()).toList(),
						deferred, caseRoot.toString());
				} finally {
					centers.close();
				}
			}
		}
	}

	private static Preset preset() {
		var preset = FluvialPreparationServiceTest.canonicalRequest(FluvialQuality.DRAFT, false).preset();
		preset.world().continent.continentType = ContinentType.MULTI;
		preset.world().continent.continentScale = 600;
		preset.fluvialErosion().maximumComputedIslands = 2;
		return preset;
	}

	private static CanonicalWorldFixture.Land islands(Continent continent) {
		return (x, z) -> {
			if (Math.abs(x) <= 160 && Math.abs(z) <= 160) return true;
			long center = continent.getNearestCenter(x, z);
			return Math.abs(x - PosUtil.unpackLeft(center)) <= 128 && Math.abs(z - PosUtil.unpackRight(center)) <= 128;
		};
	}
}
