package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static raccoonman.reterraforged.world.worldgen.hydrology.preparation.PreparationSamplingRefusalsTest.borderRequest;
import static raccoonman.reterraforged.world.worldgen.hydrology.preparation.PreparationSamplingRefusalsTest.rectangularPreset;
import static raccoonman.reterraforged.world.worldgen.hydrology.preparation.PreparationSamplingRefusalsTest.withGround;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import com.mojang.serialization.MapCodec;
import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialInputFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationProgress.Stage;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRefusedException.Kind;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRefusedException.Scope;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationResult.SkipReason;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologySolver;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;

class PreparationGrowthPublicationTest {
	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
		var preset = TestContexts.preset();
		GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42, TestContexts.TILE_SIZE, 1,
			TestContexts.BATCH_COUNT, null).close();
	}

	@Test
	void firstIslandAbsorbsTheLaterCandidateFromEitherStartingSide(@TempDir Path directory) throws Exception {
		var fromEast = prepareAbsorption(directory.resolve("east-first"), 0, true);
		var fromWest = prepareAbsorption(directory.resolve("west-first"), -1024, false);
		// This proves an orderly publication in both directions, not canonical identity or equality of geometry.
		assertNotEquals(fromEast.islands().getFirst().domainId(), fromWest.islands().getFirst().domainId());
	}

	private static FluvialPreparationResult prepareAbsorption(Path directory, int startX, boolean requireSkip) throws Exception {
		var preset = rectangularPreset();
		preset.fluvialErosion().maximumComputedIslands = 2;
		var request = new FluvialPreparationRequest(preset, withGround(preset, new BridgedGround(true)), 42L, new BlockPos(startX, 0, 0));
		var solves = new AtomicInteger();
		var store = FluvialPreparationServiceTest.store(directory);
		var ready = new FluvialPreparationService(store, 2, () -> 1L << 30, input -> {
			solves.incrementAndGet();
			return HydrologySolver.solve(input);
		}).prepare(request, () -> false, ignored -> {});
		assertEquals(1, solves.get(), "a candidate with no available LAND must not be solved");
		assertEquals(1, ready.islands().size());
		var island = ready.islands().getFirst();
		assertTrue(island.growthSteps() > 0);
		assertEquals(0, island.excludedNodes());
		var absorbed = ready.skippedCandidates().stream().filter(candidate -> candidate.reason() == SkipReason.NO_OWNED_LAND).toList();
		if (requireSkip) assertEquals(1, absorbed.size(), "Stage H review X1 must report the selected absorbed neighbour");
		if (!absorbed.isEmpty()) {
			assertEquals(1, absorbed.size());
			assertNotEquals(island.domainId(), absorbed.getFirst().domainId());
		}
		// D9: this directional-growth fixture remains on the explicit legacy solver-injection path.
		var worldInputs = FluvialRepository.Identity.of(preset, 42);
		var legacyIdentity = new FluvialRepository.Identity(worldInputs.seed(), worldInputs.inputFingerprint(),
			FluvialInputFingerprint.settings(preset.fluvialErosion()), worldInputs.unitsPerNormalized(), worldInputs.seaLevel());
		try (var world = FluvialRepository.open(ready.storeRoot(), ready.manifestKey(), legacyIdentity, 8)) {
			assertTrue(world.overlay().owns(0, 0));
			assertTrue(world.overlay().owns(-1024, 0));
		}
		assertFalse(store.remove(ready.manifestKey()), "the READY manifest is pinned");
		try (var paths = Files.list(store.directory())) {
			assertEquals(3, paths.count(), "only the first raster, vectors and manifest were published");
		}
		try (var paths = Files.list(directory)) {
			assertEquals(List.of(store.directory()), paths.toList(), "no staging remains after publication");
		}
		return ready;
	}

	@Test
	void reclaimablePayloadCountsAtTheExactGrowthHeapBoundary() {
		var before = new PreparationLattice(0, 0, 8, 32, 32, true);
		var after = new PreparationLattice(-512, 0, 8, 96, 32, true);
		long retained = before.nodes() * 13L;
		long nextPayload = after.nodes() * 13L;
		long freshRequired = (32L << 20) + 370L * after.nodes();
		long freeWhileOldIsLive = freshRequired - retained;
		assertDoesNotThrow(() -> FluvialPreparationService.preflightGrowth(List.of(), FluvialQuality.DRAFT, after,
			freeWhileOldIsLive, retained, nextPayload));
		var refusal = assertThrows(FluvialPreparationRefusedException.class, () -> FluvialPreparationService.preflightGrowth(List.of(),
			FluvialQuality.DRAFT, after, freeWhileOldIsLive - 1, retained, nextPayload));
		assertEquals(Kind.NOT_ENOUGH_MEMORY, refusal.kind());
		assertEquals(Scope.MACHINE_OR_SESSION, refusal.scope());
		assertEquals(Math.ceilDiv(freshRequired, 1L << 20), refusal.memory().requiredMiB());
		assertEquals((freshRequired - 1) / (1L << 20), refusal.memory().availableMiB());
	}

	@Test
	void runtimeTerrainAndHeapAreMachineRefusalsButGeometricFailureIsWorldScoped() {
		assertEquals(Scope.MACHINE_OR_SESSION, new FluvialPreparationRefusedException(Kind.UNSUPPORTED_TERRAIN_TYPES, "fixture").scope());
		assertEquals(Scope.WORLD, FluvialPreparationRefusedException.islandNotEnclosed(0, 0).scope());
	}

	@Test
	void cancellationAfterGrowthPreflightIsObservedBeforeResize(@TempDir Path directory) throws IOException {
		var calls = new AtomicInteger();
		var cancelled = new AtomicBoolean();
		var service = new FluvialPreparationService(FluvialPreparationServiceTest.store(directory), 1, () -> {
			if (calls.incrementAndGet() == 2) cancelled.set(true);
			return 1L << 30;
		}, input -> { throw new AssertionError("Cancelled growth cannot reach the solver"); });
		assertThrows(CancellationException.class, () -> service.prepare(borderRequest(), () -> {
			if (!cancelled.get()) return false;
			// A later check can still cancel, but only after the sampler has already begun resizing.
			boolean resizing = StackWalker.getInstance().walk(frames -> frames.anyMatch(frame -> frame.getMethodName().equals("resize")));
			assertFalse(resizing, "growth must cancel before the buffer resize");
			return true;
		}, ignored -> {}));
		assertEquals(2, calls.get());
		try (var paths = Files.walk(directory)) {
			assertEquals(List.of(directory, directory.resolve("v" + HydrologyArtifactStore.STORE_VERSION)), paths.toList());
		}
	}

	@Test
	void firstIslandsFinishedProgressUsesItsGrownNodeCount(@TempDir Path directory) throws IOException {
		var preset = rectangularPreset();
		preset.fluvialErosion().maximumComputedIslands = 2;
		var request = new FluvialPreparationRequest(preset, withGround(preset, new BridgedGround(false)), 42L, BlockPos.ZERO);
		var events = new ArrayList<FluvialPreparationProgress>();
		var ready = new FluvialPreparationService(FluvialPreparationServiceTest.store(directory), 2, () -> 1L << 30, HydrologySolver::solve)
			.prepare(request, () -> false, events::add);
		assertEquals(2, ready.islands().size());
		var first = ready.islands().getFirst();
		var second = ready.islands().getLast();
		assertTrue(first.growthSteps() > 0);
		assertEquals(0, second.growthSteps());
		var completed = events.stream().filter(event -> event.islandIndex() == 1 && event.stage() == Stage.VERIFYING && event.stageProgress() == 1.0)
			.findFirst().orElseThrow();
		double grownShare = first.lattice().nodes() / (double) (first.lattice().nodes() + second.lattice().nodes());
		assertEquals(0.03 + (0.98 - 0.03) * grownShare, completed.totalProgress(), 1e-12);
	}

	private record BridgedGround(boolean joined) implements Noise {
		@Override
		public float compute(float x, float z, int seed) {
			boolean land = Math.abs(x) <= 96 && Math.abs(z) <= 96 || Math.abs(x + 1024) <= 80 && Math.abs(z) <= 80
				|| x >= (this.joined ? -960 : -896) && x <= -96 && z == 48;
			return land ? 0.5F : 0.0F;
		}

		@Override public float minValue() { return 0.0F; }
		@Override public float maxValue() { return 0.5F; }
		@Override public Noise mapAll(Visitor visitor) { return visitor.apply(this); }
		@Override public MapCodec<? extends Noise> codec() { throw new UnsupportedOperationException("Test-only ground noise"); }
	}
}
