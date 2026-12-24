package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassSchedulerTest.await;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.dedicated.DedicatedServer;
import raccoonman.reterraforged.test.TestJvm;
import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.network.hydrology.HydrologyControlRequest;
import raccoonman.reterraforged.network.hydrology.HydrologyControlRequest.RequestKey;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot;
import raccoonman.reterraforged.network.hydrology.HydrologyUpdate.Result;
import raccoonman.reterraforged.server.hydrology.ArrivalReadiness;
import raccoonman.reterraforged.server.hydrology.HydrologyService;
import raccoonman.reterraforged.server.hydrology.WorldHydrology;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.hydrology.ComputationProfile;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.DomainArtifactSerializer;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.LandmassKind;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassEntry;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassWorldSettings.FastMode;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.ExploredLandscape;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.CanonicalWorldFixture;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRefusedException.Scope;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.GraphAdmissionFixture;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.HeapReservations;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.LandmassPreparation;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.LandmassPreparation.FailureKind;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.MemoryNeed;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.MemoryWaiter;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.PlayHeap;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage;
import sun.misc.Unsafe;

/** Canonical source, actual preparation and the world's real store, from discovery through reopening. */
@ExtendWith(TestDeadlines.class)
@Timeout(value = TestDeadlines.WATCHDOG_MULTIPLIER * 120, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class CanonicalLandmassRoundTripTest {
	private static final long SEED = 42;
	private static final FluvialQuality QUALITY = FluvialQuality.DRAFT;
	private static final int FINE_MIN_X = 4112, FINE_MAX_X = 4752;
	private static final int SMALL_X = 8259, SMALL_Z = 67;
	private static final Point[] FINE = {new Point(4144, 48), new Point(4401, 329), new Point(4720, 624)};
	private static final Point[] DETACHED = {new Point(736, 64), new Point(849, 97), new Point(977, 113), new Point(1008, 56)};

	@BeforeAll
	static void bootstrapMinecraft() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void fineOnlyIslandIsComputedRecalledAndRepairedUnderTheSameIdentity(@TempDir Path directory) throws Exception {
		Preset preset = preset();
		var identity = FluvialRepository.Identity.of(preset, SEED);
		var store = createStore(directory, identity);
		String id;
		LandmassEntry saved;
		int[] expected;
		Session initial = session(preset, store);
		try (var world = initial.world()) {
			var plan = assertPlan(initial.source(), LandmassKind.FINE_ONLY, FINE);
			id = plan.id();
			assertEquals(FINE_MIN_X, plan.startBlockX());
			assertEquals(16, plan.startBlockZ());
			assertEquals(1677, plan.coarseLand().size(), "41 by 41 fine sites minus the four coarse holes");
			long buildsBeforeCompute = initial.source().geodesicBuilds();
			assertTrue(buildsBeforeCompute > 0, "the first lookup must build the complete region");
			assertTrue(initial.source().locate(17, 1).isEmpty(), "the island has no coarse site at the interior hole");
			assertEquals(LandmassStore.State.ABSENT, store.lookup(id).state());
			assertFalse(world.overlay().ready(FINE[0].x, FINE[0].z, FINE[0].x, FINE[0].z));
			request(world.overlay(), FINE[0], LandmassPriority.FAR_VIEW);
			expected = answers(world.overlay(), identity, FINE);
			saved = committed(store, id, plan, false, world.overlay());
			assertEquals(1, initial.computes().get());
			assertEquals(buildsBeforeCompute, initial.source().geodesicBuilds(), "compute must reuse the region discovery already completed");
		}
		assertEquals(1, initial.probeCloses().get());
		assertArrayEquals(expected, answers(initial.world().overlay(), identity, FINE), "closing metadata must preserve published read-layer answers");
		assertThrows(CancellationException.class, () -> initial.source().discoverCell(12345, 12345, 0));
		initial.source().close();
		assertEquals(1, initial.probeCloses().get(), "source closure must be idempotent");

		LandmassStore reopened = LandmassStore.open(directory, identity, ignored -> {});
		Session second = session(preset, reopened);
		try (var world = second.world()) {
			var plan = assertPlan(second.source(), LandmassKind.FINE_ONLY, FINE);
			assertEquals(id, plan.id());
			assertArrayEquals(expected, answers(world.overlay(), identity, FINE));
			assertEquals(saved.hash(), committed(reopened, id, plan, true, world.overlay()).hash());
			assertEquals(0, second.computes().get());
			assertEquals(0L, second.source().geodesicBuilds(), "reopening must use persisted geometry instead of a new region flood");
		}
		assertEquals(1, second.probeCloses().get());

		Path file = reopened.directory().resolve(saved.fileName());
		byte[] good = Files.readAllBytes(file);
		byte[] bad = good.clone();
		bad[bad.length - 1] ^= 0x10;
		Files.write(file, bad);
		LandmassStore damaged = LandmassStore.open(directory, identity, ignored -> {});
		assertEquals(LandmassStore.State.DAMAGED, damaged.lookup(id).state());
		damaged.saveSettings(damaged.settings().withFastMode(FastMode.FAST));
		Session repair = session(preset, damaged);
		try (var world = repair.world()) {
			assertArrayEquals(expected, answers(world.overlay(), identity, FINE));
			var repaired = committed(damaged, id, assertPlan(repair.source(), LandmassKind.FINE_ONLY, FINE), false, world.overlay());
			assertEquals(ComputationProfile.STANDARD, repaired.profile());
			assertEquals(saved.storedForm().storedFormHash(), repaired.storedForm().storedFormHash());
			assertEquals(saved.hash(), repaired.hash());
			assertEquals(1, repair.computes().get(), "one real compute repairs the damaged entry");
			assertEquals(0L, repair.source().geodesicBuilds(), "entry repair must adopt the intact persisted region");
			assertArrayEquals(good, Files.readAllBytes(file));
		}
		assertEquals(1, repair.probeCloses().get());
		assertEquals(LandmassStore.State.COMMITTED, LandmassStore.open(directory, identity, ignored -> {}).lookup(id).state());
	}

	@Test
	void presetFastRunsTheCanonicalSolverAndReopensAfterAStandardOverride(@TempDir Path directory) throws Exception {
		Preset preset = preset();
		preset.fluvialErosion().fastMode = true;
		var identity = FluvialRepository.Identity.of(preset, SEED);
		var point = new Point(0, 0);
		Path fastDirectory = directory.resolve("fast");
		var fastStore = createStore(fastDirectory, identity);
		Session initial = session(preset, fastStore);
		LandmassEntry saved;
		int[] expected;
		try (var world = initial.world()) {
			var plan = assertPlan(initial.source(), LandmassKind.COARSE, point);
			expected = answers(world.overlay(), identity, new Point[] {point});
			saved = committed(fastStore, plan.id(), plan, false, world.overlay());
			assertEquals(ComputationProfile.FAST, saved.profile());
			assertEquals(1, initial.computes().get());
		}

		fastStore.saveSettings(fastStore.settings().withFastMode(FastMode.STANDARD));
		var reopened = LandmassStore.open(fastDirectory, identity, ignored -> {});
		Session recalled = session(preset, reopened);
		try (var world = recalled.world()) {
			var plan = assertPlan(recalled.source(), LandmassKind.COARSE, point);
			assertArrayEquals(expected, answers(world.overlay(), identity, new Point[] {point}));
			assertEquals(saved.hash(), committed(reopened, plan.id(), plan, true, world.overlay()).hash());
			assertEquals(0, recalled.computes().get());
		}

		var standardStore = createStore(directory.resolve("standard"), identity);
		standardStore.saveSettings(standardStore.settings().withFastMode(FastMode.STANDARD));
		Session standard = session(preset, standardStore);
		try (var world = standard.world()) {
			var plan = assertPlan(standard.source(), LandmassKind.COARSE, point);
			assertEquals(saved.domainId(), plan.id());
			answers(world.overlay(), identity, new Point[] {point});
			var entry = committed(standardStore, plan.id(), plan, false, world.overlay());
			assertEquals(ComputationProfile.STANDARD, entry.profile());
			assertNotEquals(saved.storedForm().storedFormHash(), entry.storedForm().storedFormHash());
		}
	}

	private enum Trigger { CHUNK, ARRIVAL, MANUAL, PREFETCH }

	@Test
	void idleStatusUsesTheRunningOwnersWindowButLookupsDoNot() throws Exception {
		Preset preset = preset();
		CanonicalWorldFixture.Land island = (x, z) -> Math.abs(x) <= 160 && Math.abs(z) <= 160;
		var admitted = new CompletableFuture<Void>();
		var finish = new CompletableFuture<Void>();
		try (var graph = GraphAdmissionFixture.idleEpoch()) {
			// Hold the real idle coordinator inside an admitted graph window while the tick thread samples it.
			var preparation = CanonicalWorldFixture.preparation(preset, SEED, () -> {
				try {
					graph.admitIdleEpoch(500, true);
					admitted.complete(null);
					finish.join();
				} catch (IOException failure) {
					admitted.completeExceptionally(failure);
				}
				throw new CancellationException("idle status sampled");
			}, island, new AtomicInteger(), graph.collector);
			var source = new CanonicalLandmassSource(preset, SEED, CanonicalWorldFixture.context(preset, SEED, island, new AtomicInteger()),
				preparation, () -> 1L << 30, graph.collector, graph.reservations);
			try (var overlay = new LazyFluvialOverlay(source.bitmap(), source, LocalSeaRules.PROVISIONAL, 256, 1)) {
				assertTrue(overlay.manualScan(new RequestKey(0, 0, 0)).advance(1, () -> true));
				long now = System.nanoTime();
				for (int tick = 1; tick <= 40; tick++) {
					overlay.completedIdleTick(tick, now - (40 - tick) * 20_000_000L, 8_000_000L, 50_000_000L, 1);
				}
				try {
					overlay.request(0, 0, 15, 15, LandmassPriority.IDLE);
					TestDeadlines.get(admitted, 10, TimeUnit.SECONDS);
					long observed = System.nanoTime();
					overlay.completedIdleTick(41, observed, 8_000_000L, 50_000_000L, 1);
					assertEquals(IdleGenerationGate.Reason.ELIGIBLE, overlay.idleDecision(observed).reason());
					assertEquals(1, overlay.idleDecision().workers());
					assertEquals(IdleGenerationGate.Reason.MEMORY_PRESSURE, overlay.idleLookupDecision().reason());
				} finally {
					finish.complete(null);
				}
			}
		}
	}

	@Test
	void queuedArrivalUsesLiveAdmissionAfterHeapChanges(@TempDir Path directory) throws Exception {
		assertLiveAdmission(directory.resolve("recovered"), true);
		assertLiveAdmission(directory.resolve("short"), false);
	}

	/** Why a request by hand is short of memory, or that the player takes it back meanwhile. */
	private enum ByHand { GARBAGE, SHORTAGE, CANCELLED }

	/** The way of the command and of the screen's button. More than a tenth of the maximum heap is missing. */
	@ParameterizedTest
	@EnumSource
	void aLandmassAskedForByHandWaitsForACollection(ByHand request, @TempDir Path directory) throws Exception {
		Preset preset = preset();
		var store = createStore(directory, FluvialRepository.Identity.of(preset, SEED));
		var heap = new PlayHeap(1L << 30);
		var solves = new AtomicInteger();
		var attempts = new CopyOnWriteArrayList<ComputationProfile>();
		try (var canonical = playedIsland(preset, heap, solves)) {
			canonical.attachStore(store);
			// FAST would have room.
			var source = new FallbackSource(canonical, () -> null, () -> {
				heap.freeBytes.set(1L << 30);
				return null;
			}, attempts);
			try (var landscape = new ExploredLandscape(store, source, canonical.bitmap(), store.identity().unitsPerNormalized(), QUALITY, 4,
						ignored -> {}, ignored -> {});
					var world = new WorldHydrology(unstartedServer(), landscape);
					var service = new HydrologyService(world, Runnable::run, Runnable::run, Runnable::run, System::nanoTime)) {
				var overlay = landscape.overlay();
				var key = new RequestKey(0, 0, 0);
				assertTrue(overlay.manualScan(key).advance(1, () -> true), "the island is located before memory runs short");
				var target = overlay.landmasses().getFirst();
				heap.freeBytes.set(100L << 20);
				if (request == ByHand.GARBAGE) heap.collection = () -> heap.freeBytes.set(1L << 30);
				var replies = new CopyOnWriteArrayList<Result>();
				var player = new HydrologyService.Peer(key, () -> true, () -> true, () -> new HydrologyService.Border(-64, -64, 64, 64), update -> {});
				assertTrue(service.control(player, new HydrologyControlRequest.Pregenerate(key), outcome -> replies.add(outcome.code())));
				await(() -> {
					service.tick();
					return replies.size() == 2 || overlay.screenStatus(target).queueState() == HydrologySnapshot.QueueState.WAITING_FOR_MEMORY;
				}, "the request waits for memory");
				assertEquals(List.of(Result.QUEUED), replies);
				assertEquals(HydrologySnapshot.Reason.NOT_ENOUGH_MEMORY, overlay.screenStatus(target).reason());
				assertEquals(0L, heap.collector.collections());

				if (request == ByHand.CANCELLED) {
					assertTrue(service.control(player, new HydrologyControlRequest.Cancel(key), outcome -> {}));
					assertFalse(target.computing(), "the wait ends with the request");
				} else heap.passSeconds(3L);
				await(() -> {
					service.tick();
					return replies.size() == 2;
				}, "the request has its answer");
				assertEquals(request == ByHand.CANCELLED ? 0L : 1L, heap.collector.collections());
				if (request == ByHand.GARBAGE) {
					assertEquals(Result.APPLIED, replies.getLast());
					assertEquals(ComputationProfile.STANDARD, committed(store, target.id(), target.plan(), false, overlay).profile());
					assertEquals(1, solves.get());
				} else {
					assertEquals(request == ByHand.CANCELLED ? Result.CANCELLED : Result.RETRY_PENDING, replies.getLast());
					assertEquals(List.of(ComputationProfile.STANDARD), attempts, "a request never settles for the simpler mode");
					assertNull(target.kept());
					assertEquals(LandmassStore.State.ABSENT, store.lookup(target.id()).state());
				}
			}
		}
	}

	/** The world hands it only the replies to its own service. */
	private static MinecraftServer unstartedServer() throws Exception {
		var access = Unsafe.class.getDeclaredField("theUnsafe");
		access.setAccessible(true);
		return (MinecraftServer) ((Unsafe) access.get(null)).allocateInstance(DedicatedServer.class);
	}

	/** One small island in a running game with this heap. */
	private static CanonicalLandmassSource playedIsland(Preset preset, PlayHeap heap, AtomicInteger solves) {
		CanonicalWorldFixture.Land island = (x, z) -> Math.abs(x) <= 160 && Math.abs(z) <= 160;
		return new CanonicalLandmassSource(preset, SEED, CanonicalWorldFixture.context(preset, SEED, island, new AtomicInteger()),
			CanonicalWorldFixture.preparation(preset, SEED, heap.freeBytes::get, island, solves, heap.collector),
			heap.freeBytes::get, heap.collector, heap.account);
	}

	private static void assertLiveAdmission(Path directory, boolean recovered) throws Exception {
		Preset preset = preset();
		var store = createStore(directory, FluvialRepository.Identity.of(preset, SEED));
		var heap = new PlayHeap(1L << 30);
		// STANDARD lacks more than a tenth of the maximum heap, and a collection for another player has just shown it.
		Runnable shortage = () -> {
			heap.freeBytes.set(100L << 20);
			assertNotNull(heap.account.makeRoom(new MemoryNeed(97L << 20, true, true), () -> MemoryWaiter.ARRIVAL, Long.MAX_VALUE));
		};
		var solves = new AtomicInteger();
		try (var canonical = playedIsland(preset, heap, solves)) {
			canonical.attachStore(store);
			// FAST has room again.
			var source = new FallbackSource(canonical, () -> null, () -> {
				heap.freeBytes.set(1L << 30);
				return null;
			}, new CopyOnWriteArrayList<>());
			try (var world = new ExploredLandscape(store, source, canonical.bitmap(), store.identity().unitsPerNormalized(),
					QUALITY, 4, ignored -> {}, ignored -> {})) {
				var overlay = world.overlay();
				assertTrue(overlay.manualScan(new RequestKey(0, 0, 0)).advance(1, () -> true), "the island is located before memory runs short");
				if (recovered) shortage.run();
				world.saveSettings(store.settings().withPaused(true));
				overlay.prepareArrival(0, 0, 15, 15, progress -> {
					if (progress.landmassesReady() != 0) return;
					assertDoesNotThrow(() -> await(() -> overlay.status().queued() == 1, "arrival queued behind the pause"));
					if (recovered) heap.freeBytes.set(1L << 30);
					else shortage.run();
					assertDoesNotThrow(() -> world.saveSettings(store.settings().withPaused(false)));
				}).close();
				var target = overlay.landmasses().getFirst();
				assertEquals(1, solves.get());
				assertEquals(recovered ? HydrologySnapshot.Reason.NONE : HydrologySnapshot.Reason.FULL_MODE_MEMORY, overlay.screenStatus(target).reason());
				assertEquals(recovered ? ComputationProfile.STANDARD : ComputationProfile.FAST, committed(store, target.id(), target.plan(), false, overlay).profile());
				assertEquals(1, heap.collector.collections());
			}
		}
	}

	@Test
	void confirmedArrivalUsesFastAfterMemoryRefusal(@TempDir Path directory) throws Exception {
		assertFallbackRoundTrip(directory, memoryRefusal(), null, HydrologySnapshot.Reason.FULL_MODE_MEMORY, Trigger.ARRIVAL);
	}

	@Test
	void withdrawnArrivalDefersMemoryFailureAfterSuspension(@TempDir Path directory) throws Exception {
		assertWithdrawnArrival(directory, memoryRefusal());
	}

	@Test
	void withdrawnArrivalStillUsesFastForReproducibleRefusalAfterSuspension(@TempDir Path directory) throws Exception {
		assertWithdrawnArrival(directory, uncertifiedTerminal());
	}

	private static void assertWithdrawnArrival(Path directory, LandmassPreparation.Refused refusal) throws Exception {
		Preset preset = preset();
		preset.fluvialErosion().fastMode = false;
		var identity = FluvialRepository.Identity.of(preset, SEED);
		var store = createStore(directory, identity);
		var standard = new CompletableFuture<LandmassPreparation.Refused>();
		var attempts = new CopyOnWriteArrayList<ComputationProfile>();
		String id;
		try (var canonical = fallbackIsland(preset, new AtomicInteger())) {
			canonical.attachStore(store);
			var source = new FallbackSource(canonical, standard::join, () -> null, attempts);
			try (var world = new ExploredLandscape(store, source, canonical.bitmap(), identity.unitsPerNormalized(),
					QUALITY, 4, ignored -> {}, ignored -> {}); var arrivals = new ArrivalReadiness<Integer, String>()) {
				var overlay = world.overlay();
				try {
					assertTrue(arrivals.admit(1, "landing", 0, () -> overlay.prepareArrival(0, 0, 15, 15)));
					await(() -> !attempts.isEmpty(), "STANDARD started with confirmed arrival demand");
					world.saveSettings(store.settings().withPaused(true));
					standard.complete(refusal);
					await(() -> overlay.screenActivity().suspended() == 1, "the checkpoint between STANDARD and FAST suspended");
					assertTrue(arrivals.cancel(1));
					assertEquals(LandmassPriority.PREGENERATION, overlay.status().landmasses().getFirst().priority());
				} finally {
					standard.complete(refusal);
					world.saveSettings(store.settings().withPaused(false));
				}
				var target = overlay.landmasses().getFirst();
				id = target.id();
				assertNotNull(target.plan().identity());
				await(() -> !target.computing(), "the resumed background flight settled");
				if (refusal.reproducible()) {
					assertEquals(List.of(ComputationProfile.STANDARD, ComputationProfile.FAST), attempts);
					assertEquals(ComputationProfile.FAST, committed(store, id, target.plan(), false, overlay).profile());
				} else {
					assertEquals(List.of(ComputationProfile.STANDARD), attempts);
					assertEquals(HydrologySnapshot.State.TEMPORARILY_UNAVAILABLE, overlay.screenStatus(target).state());
					assertEquals(HydrologySnapshot.Reason.NOT_ENOUGH_MEMORY, overlay.screenStatus(target).reason());
					assertNull(target.kept());
				}
			}
		}
		var reopened = LandmassStore.open(directory, identity, ignored -> {});
		assertEquals(refusal.reproducible() ? LandmassStore.State.COMMITTED : LandmassStore.State.ABSENT, reopened.lookup(id).state());
	}

	@Test
	void confirmedArrivalUsesFastAfterUncertifiedTerminal(@TempDir Path directory) throws Exception {
		assertFallbackRoundTrip(directory, uncertifiedTerminal(), null, HydrologySnapshot.Reason.ADAPTIVE_SUPPORT_UNCERTIFIED, Trigger.ARRIVAL);
	}

	@Test
	void prefetchUsesFastForReproducibleRefusal(@TempDir Path directory) throws Exception {
		assertFallbackRoundTrip(directory, uncertifiedTerminal(), null, HydrologySnapshot.Reason.ADAPTIVE_SUPPORT_UNCERTIFIED, Trigger.PREFETCH);
	}

	@Test
	void manualTargetUsesFastAfterStorageFailure(@TempDir Path directory) throws Exception {
		assertFallbackRoundTrip(directory, arcFailure(), null, HydrologySnapshot.Reason.IO_ERROR, Trigger.MANUAL);
	}

	@Test
	void confirmedArrivalKeepsRiversAfterFastMemoryRefusal(@TempDir Path directory) throws Exception {
		assertFallbackRoundTrip(directory, uncertifiedTerminal(), memoryRefusal(), HydrologySnapshot.Reason.NOT_ENOUGH_MEMORY, Trigger.ARRIVAL);
	}

	@Test
	void confirmedArrivalKeepsRiversWhenNeitherProfileFits(@TempDir Path directory) throws Exception {
		assertFallbackRoundTrip(directory, memoryRefusal(), memoryRefusal(), HydrologySnapshot.Reason.NOT_ENOUGH_MEMORY, Trigger.ARRIVAL);
	}

	@Test
	void manualTargetRetriesAfterFastMemoryRefusal(@TempDir Path directory) throws Exception {
		assertTemporaryFastMemoryRefusal(directory, Trigger.MANUAL, FastMode.STANDARD, uncertifiedTerminal(),
			ComputationProfile.FAST, HydrologySnapshot.Reason.ADAPTIVE_SUPPORT_UNCERTIFIED);
	}

	@Test
	void manualTargetRetriesAfterConfiguredFastMemoryRefusal(@TempDir Path directory) throws Exception {
		assertTemporaryFastMemoryRefusal(directory, Trigger.MANUAL, FastMode.FAST, uncertifiedTerminal(),
			ComputationProfile.FAST, HydrologySnapshot.Reason.QUICK_HYDROLOGY);
	}

	private static LandmassPreparation.Refused memoryRefusal() {
		var memory = new LandmassPreparation.MemoryRequirement(new LandmassPreparation.Named(QUALITY), SyntheticLandmasses.NEVER_FITS_BYTES, 384L << 20);
		return new LandmassPreparation.Refused(FailureKind.NOT_ENOUGH_MEMORY, Scope.MACHINE_OR_SESSION,
			"Preparation exceeds the available heap", null, memory, null, null);
	}

	private static LandmassPreparation.Refused arcFailure() {
		var crossing = new AdaptiveDrainage.Refusal(AdaptiveDrainage.Reason.UNCERTIFIED_CROSSING, "Cannot certify crossing");
		crossing.initCause(new IOException("Arc storage write failed"));
		return LandmassPreparation.adaptiveRefusal(crossing);
	}

	@Test
	void fallbackChunkUsesFastAfterFullModeMemoryRefusal(@TempDir Path directory) throws Exception {
		assertFallbackRoundTrip(directory, memoryRefusal(), null, HydrologySnapshot.Reason.FULL_MODE_MEMORY, Trigger.CHUNK);
	}

	@Test
	void fallbackChunkUsesFastAfterArcStorageFailure(@TempDir Path directory) throws Exception {
		assertFallbackRoundTrip(directory, arcFailure(), null, HydrologySnapshot.Reason.IO_ERROR, Trigger.CHUNK);
	}

	@Test
	void fallbackChunkUsesFastAfterUncertifiedTerminal(@TempDir Path directory) throws Exception {
		assertFallbackRoundTrip(directory, uncertifiedTerminal(), null, HydrologySnapshot.Reason.ADAPTIVE_SUPPORT_UNCERTIFIED, Trigger.CHUNK);
	}

	@Test
	void fallbackChunkKeepsLegacyRiversAfterFastAlsoRefuses(@TempDir Path directory) throws Exception {
		var fast = new LandmassPreparation.Refused(FailureKind.TOO_LARGE_FOR_BUDGET, Scope.MACHINE_OR_SESSION,
			"Quick solve exceeds the node budget", null, null, null, null);
		assertFallbackRoundTrip(directory, uncertifiedTerminal(), fast, HydrologySnapshot.Reason.OVER_NODE_BUDGET, Trigger.CHUNK);
	}

	@Test
	void fallbackChunkKeepsLegacyRiversAfterFastMemoryRefusal(@TempDir Path directory) throws Exception {
		assertFallbackRoundTrip(directory, uncertifiedTerminal(), memoryRefusal(), HydrologySnapshot.Reason.NOT_ENOUGH_MEMORY, Trigger.CHUNK);
	}

	private static LandmassPreparation.Refused uncertifiedTerminal() {
		return LandmassPreparation.adaptiveRefusal(new AdaptiveDrainage.Refusal(
			AdaptiveDrainage.Reason.UNCERTIFIED_TERMINAL, "No certified outlet"));
	}

	private static void assertFallbackRoundTrip(Path directory, LandmassPreparation.Refused standard,
			@Nullable LandmassPreparation.Refused fast, HydrologySnapshot.Reason liveReason, Trigger trigger) throws Exception {
		Preset preset = preset();
		preset.fluvialErosion().fastMode = false;
		var identity = FluvialRepository.Identity.of(preset, SEED);
		var store = createStore(directory, identity);
		var saved = generateFallbackChunk(preset, store, standard, fast, liveReason, false, trigger);
		var reopened = LandmassStore.open(directory, identity, ignored -> {});
		var recalled = generateFallbackChunk(preset, reopened, standard, fast,
			fast == null ? HydrologySnapshot.Reason.QUICK_HYDROLOGY : liveReason, true, trigger);
		assertEquals(saved.domainId(), recalled.domainId());
		assertEquals(saved.hash(), recalled.hash());
	}

	private static CanonicalLandmassSource fallbackIsland(Preset preset, AtomicInteger solves) {
		CanonicalWorldFixture.Land island = (x, z) -> Math.abs(x) <= 160 && Math.abs(z) <= 160;
		return new CanonicalLandmassSource(preset, SEED,
			CanonicalWorldFixture.context(preset, SEED, island, new AtomicInteger()),
			CanonicalWorldFixture.preparation(preset, SEED, () -> 384L << 20, island, solves));
	}

	private static void assertTemporaryFastMemoryRefusal(Path directory, Trigger trigger, FastMode mode,
			LandmassPreparation.Refused standardFailure, ComputationProfile retryProfile, HydrologySnapshot.Reason liveReason) throws Exception {
		Preset preset = preset();
		var store = createStore(directory, FluvialRepository.Identity.of(preset, SEED));
		store.saveSettings(store.settings().withFastMode(mode));
		var expected = mode == FastMode.FAST ? List.of(ComputationProfile.FAST) : List.of(ComputationProfile.STANDARD, ComputationProfile.FAST);
		var attempts = new CopyOnWriteArrayList<ComputationProfile>();
		var solves = new AtomicInteger();
		var standard = new AtomicReference<>(standardFailure);
		var fast = new AtomicReference<>(memoryRefusal());
		try (var canonical = fallbackIsland(preset, solves)) {
			canonical.attachStore(store);
			var source = new FallbackSource(canonical, standard::get, fast::get, attempts);
			try (var world = new ExploredLandscape(store, source, canonical.bitmap(), store.identity().unitsPerNormalized(),
					QUALITY, 4, ignored -> {}, ignored -> {})) {
				var overlay = world.overlay();
				startSolve(trigger, overlay, preset);
				assertEquals(expected, attempts);
				assertEquals(0, solves.get());
				assertEquals(1, overlay.landmasses().size());
				var target = overlay.landmasses().getFirst();
				var failed = overlay.screenStatus(target);
				assertEquals(HydrologySnapshot.State.TEMPORARILY_UNAVAILABLE, failed.state());
				assertEquals(HydrologySnapshot.Reason.NOT_ENOUGH_MEMORY, failed.reason());
				assertNull(target.kept());
				assertEquals(LandmassStore.State.ABSENT, store.lookup(target.id()).state());

				// Free memory without removing a reproducible STANDARD refusal.
				if (!standardFailure.reproducible()) standard.set(null);
				fast.set(null);
				attempts.clear();
				startSolve(trigger, overlay, preset);
				assertEquals(List.of(retryProfile), attempts);
				assertEquals(1, solves.get());
				assertEquals(liveReason, overlay.screenStatus(target).reason());
				var entry = committed(store, target.id(), target.plan(), false, overlay);
				assertEquals(retryProfile, entry.profile());
			}
		}
	}

	private static LandmassEntry generateFallbackChunk(Preset preset, LandmassStore store, LandmassPreparation.Refused standard,
			@Nullable LandmassPreparation.Refused fast, HydrologySnapshot.Reason reason, boolean recalled, Trigger trigger) throws Exception {
		var attempts = new CopyOnWriteArrayList<ComputationProfile>();
		var solves = new AtomicInteger();
		try (var canonical = fallbackIsland(preset, solves)) {
			// ExploredLandscape only attaches the store automatically for an unwrapped canonical source.
			canonical.attachStore(store);
			var source = new FallbackSource(canonical, () -> standard, () -> fast, attempts);
			try (var world = new ExploredLandscape(store, source, canonical.bitmap(), store.identity().unitsPerNormalized(),
					QUALITY, 4, ignored -> {}, ignored -> {})) {
				var overlay = world.overlay();
				startSolve(trigger, overlay, preset);
				// No blocking ownership lookup may initiate or promote the requested solve before these checks.
				assertEquals(recalled ? List.of() : List.of(ComputationProfile.STANDARD, ComputationProfile.FAST), attempts);
				assertEquals(!recalled && fast == null ? 1 : 0, solves.get());
				var targets = overlay.landmasses();
				assertEquals(1, targets.size());
				var target = targets.getFirst();
				var row = overlay.screenStatus(target);
				assertEquals(fast == null ? HydrologySnapshot.State.READY : HydrologySnapshot.State.REFUSED, row.state());
				assertEquals(reason, row.reason());
				assertEquals(recalled, target.kept().recalled());
				if (fast == null) {
					var entry = committed(store, target.id(), target.plan(), recalled, overlay);
					assertEquals(ComputationProfile.FAST, entry.profile());
					assertTrue(overlay.owns(0, 0));
					assertEquals(target.start(), overlay.ownerStart(0, 0));
					return entry;
				}
				var found = store.lookup(target.id());
				assertEquals(LandmassStore.State.COMMITTED, found.state());
				assertFalse(found.entry().ready());
				assertEquals(fast.kind().name(), found.entry().refusalKind());
				String detail = fast.reproducible() ? fast.message() : fast.kind() + ": " + fast.message();
				assertEquals(detail, found.entry().refusalDetail());
				assertEquals(ExplorationStatus.State.LEGACY_RIVERS, overlay.status().landmasses().getFirst().state());
				assertEquals(LazyFluvialOverlay.NO_OWNER, overlay.ownerStart(0, 0));
				assertUnowned(overlay, store.identity(), new Point(0, 0));
				return found.entry();
			}
		}
	}

	private static void startSolve(Trigger trigger, LazyFluvialOverlay overlay, Preset preset) throws Exception {
		switch (trigger) {
			case CHUNK -> {
				var context = GeneratorContext.makeCached(preset, TestContexts.noise(preset), (int) SEED,
					TestContexts.TILE_SIZE, TestContexts.BATCH_COUNT, true, overlay);
				try {
					context.cache.queueAtChunk(0, 0);
					assertTrue(Float.isFinite(context.cache.provideAtChunk(0, 0).lookup(0, 0).height));
				} finally {
					context.close();
				}
			}
			case ARRIVAL -> {
				try (var lease = overlay.prepareArrival(0, 0, 15, 15)) {
					assertTrue(overlay.ready(0, 0, 15, 15));
				}
			}
			case MANUAL -> {
				var scan = overlay.manualScan(new RequestKey(0, 0, 0));
				assertTrue(scan.advance(1, () -> true));
				var target = scan.targets().getFirst();
				overlay.offerManual(target);
				await(() -> !target.computing(), "the manual target settled");
			}
			case PREFETCH -> {
				overlay.request(0, 0, 15, 15, LandmassPriority.PREGENERATION);
				await(() -> overlay.pendingRequests() == 0 && !overlay.landmasses().isEmpty()
					&& !overlay.landmasses().getFirst().computing(), "the speculative request settled");
			}
		}
	}

	private record FallbackSource(CanonicalLandmassSource canonical, Supplier<LandmassPreparation.Refused> standard,
			Supplier<LandmassPreparation.Refused> fast, List<ComputationProfile> attempts) implements LandmassSource {
		@Override public List<Plan> locate(int x, int z) { return canonical.locate(x, z); }
		@Override public boolean supportsCellDiscovery() { return true; }
		@Override public int discoveryCellSize() { return canonical.discoveryCellSize(); }
		@Override public HeapReservations reservations() { return canonical.reservations(); }
		@Override public CellDiscovery discoverCell(int x, int z, int reach) { return canonical.discoverCell(x, z, reach); }
		@Override public boolean supportsInPlaceSuspension() { return true; }
		@Override public void cancelPending() { canonical.cancelPending(); }

		@Override
		public Outcome compute(Plan plan, Work work) {
			assertTrue(attempts.size() < 2, "one attempt per profile before a durable decision");
			attempts.add(work.profile());
			var refusal = (work.profile().isFast() ? fast : standard).get();
			return refusal == null ? canonical.compute(plan, work) : CanonicalLandmassSource.refusal(refusal);
		}
	}

	@Test
	void detachedFineIslandReopensAsAWholeAndUnrepresentedRawIslandDoesNotSchedule(@TempDir Path directory) throws Exception {
		// Keep the real memory admission at 512 MiB without charging this fixture for earlier suites' retained test state.
		Path scratch = directory.toAbsolutePath();
		Path log = scratch.resolve("detached-roundtrip-child.log");
		Process child = new ProcessBuilder(TestJvm.fixedBudget("detached-roundtrip", 512, "-Djava.awt.headless=true", "-Djava.io.tmpdir=" + scratch,
			"-XX:-UsePerfData", "-cp", System.getProperty("java.class.path"), DetachedRoundTripChild.class.getName(), scratch.toString()))
			.directory(scratch.toFile()).redirectErrorStream(true).redirectOutput(log.toFile()).start();
		boolean exited;
		try {
			exited = TestDeadlines.await(child, 100, TimeUnit.SECONDS);
		} finally {
			if (child.isAlive()) {
				child.destroyForcibly();
				assertTrue(TestDeadlines.await(child, 10, TimeUnit.SECONDS), "the stopped detached-island child did not exit");
			}
		}
		String output = Files.readString(log, StandardCharsets.UTF_8);
		assertTrue(exited, () -> "detached-island child timed out; " + TestDeadlines.load() + "\n" + output);
		assertEquals(0, child.exitValue(), () -> "detached-island child failed:\n" + output);
		assertTrue(Files.isRegularFile(scratch.resolve("detached-roundtrip.complete")), () -> "round trip did not finish:\n" + output);
	}

	public static final class DetachedRoundTripChild {
		public static void main(String[] args) throws Exception {
			Path scratch = Path.of(args[0]);
			bootstrapMinecraft();
			assertDetachedRoundTrip(scratch);
			Files.createFile(scratch.resolve("detached-roundtrip.complete"));
		}
	}

	private static void assertDetachedRoundTrip(Path directory) throws Exception {
		Preset preset = preset();
		var identity = FluvialRepository.Identity.of(preset, SEED);
		var store = createStore(directory, identity);
		Session initial = session(preset, store);
		String id;
		int[] expected;
		LandmassEntry saved;
		try (var world = initial.world()) {
			// This disconnected 5 by 5 block component contains no fixed-16 LAND sample.
			assertTrue(initial.source().discoverCell(Math.floorDiv(SMALL_X, initial.source().discoveryCellSize()),
				Math.floorDiv(SMALL_Z, initial.source().discoveryCellSize()), 0).plans().isEmpty());
			assertUnowned(world.overlay(), identity, new Point(SMALL_X, SMALL_Z));
			assertUnowned(world.overlay(), identity, new Point(SMALL_X + 1, SMALL_Z + 1));
			assertTrue(store.explored().isEmpty());
			assertEquals(0, initial.computes().get());

			var plan = assertPlan(initial.source(), LandmassKind.FINE_ONLY, DETACHED);
			id = plan.id();
			assertNotEquals(id, initial.source().locate(0, 0).getFirst().id());
			assertEquals(16, plan.coarseLand().spacing());
			assertEquals(119, plan.coarseLand().size(), "the fine identity spans the entire fixed-grid rectangle");
			assertEquals(LandmassStore.State.ABSENT, store.lookup(id).state());
			assertTrue(DETACHED[2].x > 768);
			// The final point has only SEA corners. It reaches an owned fixed-grid donor in 24 raw steps.
			request(world.overlay(), DETACHED[3], LandmassPriority.PREGENERATION);
			expected = answers(world.overlay(), identity, DETACHED);
			saved = committed(store, id, plan, false, world.overlay());
			assertEquals(1, initial.computes().get());
		}
		assertEquals(1, initial.probeCloses().get());

		LandmassStore reopened = LandmassStore.open(directory, identity, ignored -> {});
		Session second = session(preset, reopened);
		try (var world = second.world()) {
			var plan = assertPlan(second.source(), LandmassKind.FINE_ONLY, DETACHED);
			assertEquals(id, plan.id());
			assertArrayEquals(expected, answers(world.overlay(), identity, DETACHED));
			assertEquals(saved.hash(), committed(reopened, id, plan, true, world.overlay()).hash());
			assertUnowned(world.overlay(), identity, new Point(SMALL_X, SMALL_Z));
			assertEquals(0, second.computes().get());
			assertEquals(0L, second.source().geodesicBuilds(), "fine ownership must survive reopening");
		}
		assertEquals(1, second.probeCloses().get());
	}

	private static LandmassEntry committed(LandmassStore store, String id, LandmassSource.Plan plan, boolean recalled,
		LazyFluvialOverlay overlay) throws IOException {
		var found = store.lookup(id);
		assertEquals(LandmassStore.State.COMMITTED, found.state());
		var entry = assertReady(found.entry());
		assertEquals(LandmassEntry.Origin.EXPLORED, entry.origin());
		assertEquals(QUALITY.nodeBudget(), entry.nodeBudget());
		assertEquals(plan.coarseLand().spacing(), entry.coarseLand().spacing());
		var codec = new DomainArtifactSerializer();
		assertArrayEquals(codec.serialize(plan.identity()), codec.serialize(entry.descriptor()));
		var explored = store.explored();
		assertEquals(List.of(id), explored.stream().map(LandmassStore.Listed::domainId).toList());
		assertEquals(entry.hash(), explored.getFirst().entry().hash());
		var status = overlay.status().landmasses().stream().filter(item -> id.equals(item.id())).findFirst().orElseThrow();
		assertEquals(ExplorationStatus.State.READY, status.state());
		assertEquals(plan.identityKind(), status.identityKind());
		assertEquals(plan.coarseLand().spacing(), status.identitySpacing());
		assertEquals(recalled, status.recalled());
		assertTrue(status.bytes() > 0);
		return entry;
	}

	private static LandmassEntry assertReady(LandmassEntry entry) {
		assertNotNull(entry);
		assertTrue(entry.ready(), () -> "refused: " + entry.refusalKind());
		return entry;
	}

	private static LandmassSource.Plan assertPlan(CanonicalLandmassSource source, LandmassKind kind, Point... starts) {
		LandmassSource.Plan previous = null;
		for (Point start : starts) {
			var found = source.discoverCell(Math.floorDiv(start.x, source.discoveryCellSize()),
				Math.floorDiv(start.z, source.discoveryCellSize()), 0).plans().stream()
				.filter(plan -> plan.identityKind() == kind).toList();
			assertEquals(1, found.size(), () -> "canonical plans near " + start + ": " + found);
			var current = found.getFirst();
			if (previous != null) {
				assertEquals(previous.id(), current.id());
				assertArrayEquals(previous.coarseLand().nodes(), current.coarseLand().nodes());
			}
			previous = current;
		}
		return previous;
	}

	private static void request(LazyFluvialOverlay overlay, Point point, LandmassPriority priority) throws InterruptedException {
		overlay.request(point.x, point.z, point.x, point.z, priority);
		await(() -> overlay.ready(point.x, point.z, point.x, point.z), "the requested canonical landmass is ready");
	}

	private static int[] answers(LazyFluvialOverlay overlay, FluvialRepository.Identity identity, Point[] points) {
		int[] result = new int[points.length * 4];
		for (int i = 0; i < points.length; i++) {
			Point p = points[i];
			assertTrue(overlay.owns(p.x, p.z), () -> "missing ownership at " + p + ": " + overlay.status().landmasses());
			Cell cell = terrainCell(identity, p);
			overlay.mark(cell, p.x, p.z);
			overlay.compose(cell, p.x, p.z);
			result[4 * i] = Float.floatToRawIntBits(cell.height);
			result[4 * i + 1] = Float.floatToRawIntBits(cell.fluvialWaterLevel);
			result[4 * i + 2] = cell.fluvialLandform;
			result[4 * i + 3] = cell.terrain.getId();
		}
		return result;
	}

	private static void assertUnowned(LazyFluvialOverlay overlay, FluvialRepository.Identity identity, Point p) {
		Cell cell = terrainCell(identity, p);
		float height = cell.height;
		assertFalse(overlay.owns(p.x, p.z));
		assertFalse(overlay.suppressesLegacyRivers(cell, p.x, p.z));
		overlay.mark(cell, p.x, p.z);
		assertFalse(overlay.compose(cell, p.x, p.z));
		assertEquals(height, cell.height);
		assertEquals(TerrainType.FLATS, cell.terrain);
	}

	private static Cell terrainCell(FluvialRepository.Identity identity, Point p) {
		Cell cell = new Cell();
		cell.height = (float) (identity.seaLevel() / identity.unitsPerNormalized()) + .05F + Math.floorMod(p.x + p.z, 7) / 4096F;
		cell.terrain = TerrainType.FLATS;
		return cell;
	}

	private static LandmassStore createStore(Path directory, FluvialRepository.Identity identity) throws IOException, FluvialOverlayUnavailableException {
		LandmassStore.create(directory, identity, QUALITY.nodeBudget()).finish();
		var store = LandmassStore.open(directory, identity, ignored -> {});
		store.saveSettings(store.settings().withWorkers(2, 2));
		return store;
	}

	private static Preset preset() {
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.fluvialErosion().quality = QUALITY;
		return preset;
	}

	private static Session session(Preset preset, LandmassStore store) throws IOException {
		var computes = new AtomicInteger();
		var probeCloses = new AtomicInteger();
		var source = new CanonicalLandmassSource(preset, SEED,
			CanonicalWorldFixture.context(preset, SEED, CanonicalLandmassRoundTripTest::land, probeCloses),
			CanonicalWorldFixture.preparation(preset, SEED, () -> 384L << 20, CanonicalLandmassRoundTripTest::land, computes));
		return new Session(new ExploredLandscape(store, source, source.bitmap(), store.identity().unitsPerNormalized(), QUALITY, 4,
			ignored -> {}, ignored -> {}), source, computes, probeCloses);
	}

	private static boolean land(int x, int z) {
		return Math.abs(x) <= 160 && Math.abs(z) <= 160
			|| x >= 736 && x <= 992 && z >= 48 && z <= 144
			|| x > 992 && x <= 1016 && z == 56
			|| x >= FINE_MIN_X && x <= FINE_MAX_X && z >= 16 && z <= 656 && (x % 256 != 0 || z % 256 != 0)
			|| Math.abs(x - SMALL_X) <= 2 && Math.abs(z - SMALL_Z) <= 2;
	}

	private record Point(int x, int z) {}
	private record Session(ExploredLandscape world, CanonicalLandmassSource source, AtomicInteger computes, AtomicInteger probeCloses) {}
}
