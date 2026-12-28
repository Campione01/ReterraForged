package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;

import it.unimi.dsi.fastutil.Hash;
import it.unimi.dsi.fastutil.HashCommon;
import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.SpawnType;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialRunoffProfile;
import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.hydrology.ComputationProfile;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialInputFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyBounds;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainId;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainIntegrity;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.IslandDomainResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.LandmassKind;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationProgress.Stage;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRequest.Origin;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRefusedException.Kind;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRefusedException.Scope;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.LandmassPreparation.Budget;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.LandmassPreparation.Cancelled;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.LandmassPreparation.Computed;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.LandmassPreparation.FailureKind;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.LandmassPreparation.Named;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.LandmassPreparation.NotLand;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.LandmassPreparation.Plan;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.LandmassPreparation.Refused;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.LandmassPreparation.Resolved;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.LandmassPreparation.UnownedLand;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveMaterialAdmissionTest;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionSolver;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverDeltas;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverPieces;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolverColumns;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HeapRegions;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ClimateRunoffControls;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.TerraceDrainage.BlockBase;

/** Cheap public-contract checks; real-island stored-form and timing proofs run separately from the 512 MiB suite. */
class LandmassPreparationTest {
	private static final long SEED = 42;

	@BeforeAll
	static void bootstrap() { TestContexts.bootstrapMinecraft(); }

	@Test
	void modeOffAndCancellationAreValueOutcomesWithoutASpawnSearch() {
		var preset = TestContexts.preset();
		var preparation = new LandmassPreparation(preset, TestContexts.noise(preset), SEED);
		var off = assertInstanceOf(Refused.class, preparation.resolve(BlockPos.ZERO, work(() -> false)));
		assertEquals(FailureKind.MODE_OFF, off.kind());
		assertEquals(Kind.MODE_OFF, off.preparation().kind());
		assertEquals(Scope.WORLD, off.scope());
		assertInstanceOf(Cancelled.class, preparation.resolve(BlockPos.ZERO, work(() -> true)));
		assertNoOwnedThreads();
	}

	@Test
	void exactSeaPointReturnsNotLandAndDoesNotChangeCallerSettings() {
		var preset = ocean();
		preset.world().properties.spawnType = SpawnType.USER_SELECTED;
		preset.fluvialErosion().maximumComputedIslands = 5;
		preset.fluvialErosion().quality = FluvialQuality.DETAILED;
		var input = FluvialInputFingerprint.from(preset);
		var settings = FluvialInputFingerprint.settings(preset.fluvialErosion());
		var preparation = new LandmassPreparation(preset, TestContexts.noise(preset), SEED, () -> 1L);
		for (BlockPos point : List.of(new BlockPos(-113, 91, 257), new BlockPos(-112, 91, 256))) {
			var result = assertInstanceOf(NotLand.class, preparation.resolve(point, work(() -> false), null));
			assertEquals(point, result.position());
		}
		assertEquals(SpawnType.USER_SELECTED, preset.world().properties.spawnType);
		assertEquals(5, preset.fluvialErosion().maximumComputedIslands);
		assertEquals(FluvialQuality.DETAILED, preset.fluvialErosion().quality);
		assertEquals(input, FluvialInputFingerprint.from(preset));
		assertEquals(settings, FluvialInputFingerprint.settings(preset.fluvialErosion()));
		assertNoOwnedThreads();
	}

	@Test
	void concurrentCallsKeepTheirCallerAsCoordinatorAndHaveIndependentCancellation() throws Exception {
		var preset = ocean();
		var preparation = new LandmassPreparation(preset, TestContexts.noise(preset), SEED);
		var entered = new CountDownLatch(2);
		try (var callers = Executors.newFixedThreadPool(2, task -> {
			var thread = new Thread(task, "landmass-api-test-caller");
			thread.setDaemon(true);
			return thread;
		})) {
			var first = callers.submit(() -> concurrentResolve(preparation, entered, true));
			var second = callers.submit(() -> concurrentResolve(preparation, entered, false));
			assertInstanceOf(Cancelled.class, TestDeadlines.get(first, 15, TimeUnit.SECONDS));
			assertInstanceOf(NotLand.class, TestDeadlines.get(second, 15, TimeUnit.SECONDS));
			var both = new CountDownLatch(2);
			var third = callers.submit(() -> concurrentResolve(preparation, both, false));
			var fourth = callers.submit(() -> concurrentResolve(preparation, both, false));
			assertInstanceOf(NotLand.class, TestDeadlines.get(third, 15, TimeUnit.SECONDS));
			assertInstanceOf(NotLand.class, TestDeadlines.get(fourth, 15, TimeUnit.SECONDS));
		}
		assertInstanceOf(NotLand.class, preparation.resolve(BlockPos.ZERO, work(() -> false)));
		assertNoOwnedThreads();
	}

	@Test
	void oneWorkerUsesRequestedPriorityAndRestoresTheCoordinatorOnReturnCancellationAndRefusal() {
		var preset = realistic();
		var heap = new AtomicLong(256L << 20);
		var preparation = CanonicalWorldFixture.preparation(preset, SEED, heap::get,
			(x, z) -> Math.abs(x) <= 32 && Math.abs(z) <= 32, new AtomicInteger());
		Thread caller = Thread.currentThread();
		int original = caller.getPriority();
		int requested = original == 4 ? 3 : 4;
		var checkpoints = new AtomicInteger();
		var stop = new AtomicBoolean();
		PreparationWork work = new PreparationWork() {
			@Override public boolean cancelled() { return stop.get(); }
			@Override public int threadPriority() { return requested; }
			@Override public int checkpoint(boolean await) {
				if (await) assertSame(caller, Thread.currentThread());
				assertEquals(requested, Thread.currentThread().getPriority());
				checkpoints.incrementAndGet();
				return 1;
			}
		};
		assertInstanceOf(NotLand.class, preparation.resolve(new BlockPos(512, 0, 512), work));
		assertEquals(original, caller.getPriority());
		var actual = assertInstanceOf(Resolved.class, preparation.resolve(BlockPos.ZERO, work)).descriptor();
		var plan = assertInstanceOf(Plan.class, preparation.plan(actual, new Budget(500_000)));
		var sampled = new AtomicBoolean();
		assertInstanceOf(Cancelled.class, preparation.compute(plan, work, event -> {
			assertEquals(requested, Thread.currentThread().getPriority());
			if (event.stage() == Stage.SAMPLING && event.stageProgress() > 0.0) {
				sampled.set(true);
				stop.set(true);
			}
		}));
		assertTrue(sampled.get());
		assertEquals(original, caller.getPriority());
		stop.set(false);
		heap.set(1);
		assertEquals(FailureKind.NOT_ENOUGH_MEMORY, assertInstanceOf(Refused.class, preparation.compute(plan, work)).kind());
		assertEquals(original, caller.getPriority());
		assertTrue(checkpoints.get() > 3);
		assertNoOwnedThreads();
	}

	@Test
	void initialEstimateIsAvailableWithoutClaimingFinalCoverageOrEnteringMemoryAdmission() {
		var preset = realistic();
		var admissions = new AtomicInteger();
		var preparation = new LandmassPreparation(preset, TestContexts.noise(preset), SEED, () -> {
			admissions.incrementAndGet();
			return 1L;
		});
		var plan = assertInstanceOf(Plan.class, preparation.plan(descriptor(preset), new Budget(500_000)));
		var lattice = plan.initialLattice();
		assertTrue(plan.initialEstimateContainsBlock(lattice.originX(), lattice.originZ()));
		assertTrue(plan.initialEstimateContainsBlock(lattice.maxX(), lattice.maxZ()));
		assertFalse(plan.initialEstimateContainsBlock(lattice.maxX() + 1, lattice.originZ()));
		assertFalse(plan.initialEstimateContainsBlock(lattice.originX() - 1, lattice.originZ()));
		assertFalse(plan.initialEstimateContainsBlock(lattice.originX(), lattice.maxZ() + 1));
		assertEquals(new HydrologyBounds(0, 0, 0, 0), plan.identityBounds());
		assertEquals(0, admissions.get());
	}

	@Test
	void plansExposeWholeCapAndActualInitialAndGrowthHeapWithoutChangingThePreset() {
		var preset = realistic();
		var preparation = new LandmassPreparation(preset, TestContexts.noise(preset), SEED);
		var descriptor = descriptor(preset);
		var named = assertInstanceOf(Plan.class, preparation.plan(descriptor, new Named(FluvialQuality.DRAFT)));
		assertEquals(PreparationLattice.coverageCandidate(new HydrologyBounds(0, 0, 0, 0), FluvialQuality.DRAFT.nodeBudget(), 8).orElseThrow(), named.initialLattice());
		assertTrue(named.initialLattice().enclosed());
		assertTrue(named.requiredHeapBytes() > 256L << 20);
		assertTrue(named.initialHeapBytes() < 112L << 20);
		var initial = named.initialLattice();
		// 365 bytes a node on a small lattice, from 247,634 nodes on 64 MiB and 94 bytes a node: 14 of the input, 18 settled, 38 of the
		// epochs, 16 for the slope and own copies of rock, rain and cover, 8 for layers.
		assertEquals((64L << 20) + 94L * FluvialQuality.DRAFT.nodeBudget() - 365L * initial.nodes(),
			named.requiredHeapBytes() - named.initialHeapBytes());
		var grown = new PreparationLattice(initial.originX(), initial.originZ(), initial.spacing(), initial.width() + 64, initial.height(), true);
		assertTrue(named.growthHeapBytes(initial, grown) > named.initialHeapBytes());
		// A growth step holds both ground arrays or the grown lattice's full arrays (365 bytes per node), whichever is more.
		assertEquals(Math.max((long) grown.nodes() * 365, 13L * (initial.nodes() + grown.nodes())) - (long) initial.nodes() * 365,
			named.growthHeapBytes(initial, grown) - named.initialHeapBytes());
		assertTrue(named.growthHeapBytes(initial, grown) <= named.requiredHeapBytes());
		for (int budget : new int[] {250_000, 500_000, 1_000_000, 2_000_000}) {
			var plan = assertInstanceOf(Plan.class, preparation.plan(descriptor, new Budget(budget)));
			assertEquals((96L << 20) + 32 + 49L * 2400 + (64L << 20) + 94L * budget, plan.requiredHeapBytes());
			assertEquals(PreparationLattice.coverageCandidate(plan.identityBounds(), budget, 8).orElseThrow(), plan.initialLattice());
		}
		assertEquals(FluvialQuality.BALANCED, preset.fluvialErosion().quality);
	}

	@Test
	void editorAuthorsRillsFromTheFrozenPresetAndPlansReserveTheirWorkspace() {
		var preset = realistic();
		preset.rivers().rillsEnabled = true;
		var noises = TestContexts.noise(preset);
		var editor = FluvialPreparationRequest.forEditor(preset, noises, SEED);
		var coreOnly = new FluvialPreparationRequest(preset, noises, SEED);
		assertTrue(editor.authorRills());
		assertFalse(coreOnly.authorRills());
		assertEquals(coreOnly.inputFingerprint(), editor.inputFingerprint());
		assertEquals(coreOnly.settingsFingerprint(), editor.settingsFingerprint());
		assertEquals(coreOnly.spawnFirst(), editor.spawnFirst());

		var descriptor = descriptor(preset);
		var budget = new Budget(500_000);
		var preparation = new LandmassPreparation(preset, noises, SEED, editor.authorRills());
		var core = new LandmassPreparation(preset, noises, SEED, coreOnly.authorRills());
		var authoredPlan = assertInstanceOf(Plan.class, preparation.plan(descriptor, budget));
		var corePlan = assertInstanceOf(Plan.class, core.plan(descriptor, budget));
		assertEquals(corePlan.initialLattice(), authoredPlan.initialLattice());
		assertTrue(authoredPlan.initialHeapBytes() > corePlan.initialHeapBytes());
		assertThrows(IllegalArgumentException.class, () -> preparation.compute(corePlan, work(() -> false)));
		assertThrows(IllegalArgumentException.class, () -> core.compute(authoredPlan, work(() -> false)));

		preset.rivers().rillsEnabled = false;
		assertTrue(editor.authorRills(), "changing the source preset cannot change its frozen request");
		assertFalse(FluvialPreparationRequest.forEditor(preset, noises, SEED).authorRills());
	}

	@Test
	void noCoverageCandidateIsATypedBudgetRefusalWithoutALegacyCut() {
		var preset = realistic();
		var preparation = new LandmassPreparation(preset, TestContexts.noise(preset), SEED);
		var descriptor = descriptor(preset);
		var budget = assertInstanceOf(Refused.class, preparation.plan(descriptor, new Budget(8)));
		assertEquals(FailureKind.TOO_LARGE_FOR_BUDGET, budget.kind());
		assertEquals(Scope.WORLD, budget.scope());
		assertEquals(96, budget.budget().maximumSpacing());
		assertEquals(new Budget(8), budget.budget().rule());
		var large = encodedDescriptor(preset, LandmassKind.COARSE,
			new long[] {HydrologyDomainDescriptor.pack(-235, -235), HydrologyDomainDescriptor.pack(235, 235)});
		assertFalse(PreparationLattice.plan(large.samplingBounds(), 0, 0, FluvialQuality.DRAFT.nodeBudget()).enclosed());
		var named = assertInstanceOf(Refused.class, preparation.plan(large, new Named(FluvialQuality.DRAFT)));
		assertEquals(FailureKind.TOO_LARGE_FOR_BUDGET, named.kind());
		assertEquals(32, named.budget().maximumSpacing());
		assertThrows(IllegalArgumentException.class, () -> new Budget(0));
	}

	@Test
	void descriptorSeedFingerprintIntegrityAndPlanSettingsAreValidated() {
		var preset = realistic();
		var noises = TestContexts.noise(preset);
		var preparation = new LandmassPreparation(preset, noises, SEED);
		var descriptor = descriptor(preset);
		assertThrows(IllegalArgumentException.class,
			() -> new LandmassPreparation(preset, noises, SEED + 1).plan(descriptor, new Budget(500_000)));
		var foreign = resolveFixture(SEED, new IslandDomainFingerprint("a".repeat(64)));
		assertThrows(IllegalArgumentException.class, () -> preparation.plan(foreign, new Budget(500_000)));
		var corrupt = new HydrologyDomainDescriptor(descriptor.id(), descriptor.seed(), descriptor.presetFingerprint(), descriptor.algorithmVersion(),
			descriptor.canonicalAnchorX(), descriptor.canonicalAnchorZ(), descriptor.landBounds(), descriptor.samplingBounds(), descriptor.coarseSpacing(),
			descriptor.refinementSpacing(), descriptor.oceanGuardCells(), descriptor.coarseLandMask(), descriptor.coastline(), descriptor.outletBoundary(),
			descriptor.contentHash() + 1);
		assertThrows(IllegalArgumentException.class, () -> preparation.plan(corrupt, new Budget(500_000)));
		var plan = assertInstanceOf(Plan.class, preparation.plan(descriptor, new Budget(500_000)));
		var changed = preset.copy();
		changed.fluvialErosion().evolutionSeed++;
		var otherSettings = new LandmassPreparation(changed, TestContexts.noise(changed), SEED);
		assertThrows(IllegalArgumentException.class, () -> otherSettings.compute(plan, work(() -> false)));
		preset.fluvialErosion().evolutionSeed++;
		assertThrows(IllegalStateException.class, () -> preparation.plan(descriptor, new Budget(500_000)));
	}

	@Test
	void editorForecastUsesSerialPeakAndRoundsOneByteShortUpToTheNextHalfGiB() throws Exception {
		var preset = realistic();
		var clock = new AtomicLong();
		var collector = new AdmissionCollector(clock::get, () -> {});
		var preparation = new LandmassPreparation(preset, TestContexts.noise(preset), SEED, () -> 8L << 30,
			() -> { throw new AssertionError("preflight entered sampling"); }, collector, Origin.EDITOR);
		var plan = assertInstanceOf(Plan.class, preparation.plan(descriptor(preset), new Named(FluvialQuality.BALANCED)));
		FullModeMemoryForecast.Placement placement;
		var context = CanonicalWorldFixture.context(preset, SEED, (x, z) -> true, new AtomicInteger());
		try {
			placement = FullModeMemoryForecast.Placement.from(context);
		} finally {
			context.close();
		}
		int capacity = raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyWorkers.capacity();
		var input = preparation.memoryInput(plan, capacity + 2, placement, HeapRegions.NONE);
		assertEquals(capacity + 2, input.workers());
		assertEquals(capacity, input.parallelism());
		var forecast = FullModeMemoryForecast.MODEL.estimate(input);
		assertTrue(forecast.bytes() > plan.initialHeapBytes());
		assertEquals(forecast.bytes() - plan.initialHeapBytes(), forecast.maximumExcessBytes());
		long exact = forecast.bytes() + 858_993_460L;
		var free = new AtomicLong(exact);
		var account = new HeapReservations(collector, clock::get, 8L << 30, free::get);
		var other = encodedDescriptor(preset, LandmassKind.COARSE, new long[]{HydrologyDomainDescriptor.pack(3, 0)});
		var second = assertInstanceOf(Plan.class, preparation.plan(other, new Named(FluvialQuality.BALANCED)));
		var serial = List.of(input, preparation.memoryInput(second, capacity + 2, placement, HeapRegions.NONE));
		FullModeMemoryForecast model = request -> new FullModeMemoryForecast.Peak(
			request.plan() == plan ? forecast.bytes() : forecast.bytes() - 1024, 1024);
		assertNull(FluvialPreparationService.editorMemory(serial, account, model, null));
		assertEquals(0, collector.collections());
		free.decrementAndGet();
		try (var warnings = new PreparationDomainsTest.HeapWarnings()) {
			var refusal = FluvialPreparationService.editorMemory(serial, account, model,
				new FluvialPreparationService.StartWindow(plan, () -> false));
			assertNotNull(refusal);
			assertEquals(Kind.NOT_ENOUGH_MEMORY, refusal.kind());
			assertNull(refusal.memory());
			assertEquals(8704, refusal.forecast().requiredMiB());
			assertEquals(8192, refusal.forecast().maximumMiB());
			assertFalse(refusal.forecast().lowerBound());
			warnings.assertForecast();
		}
		assertEquals(1, collector.collections());
		assertEquals(0, account.live());

		// The neighbor times out, but the primary is still short. Use the same reading for
		// its warning and heap recommendation, without collecting or sampling again.
		var reads = new AtomicInteger();
		var timed = new HeapReservations(collector, clock::get, 8L << 30, () -> {
			reads.incrementAndGet();
			return exact - 1;
		});
		var largerNeighbor = (FullModeMemoryForecast) request -> new FullModeMemoryForecast.Peak(
			request.plan() == plan ? forecast.bytes() : forecast.bytes() + (1L << 30), 0);
		try (var warnings = new PreparationDomainsTest.HeapWarnings()) {
			var refusal = FluvialPreparationService.editorMemory(serial, timed, largerNeighbor,
				new FluvialPreparationService.StartWindow(plan, () -> true));
			assertNotNull(refusal);
			assertEquals(8704, refusal.forecast().requiredMiB());
			warnings.assertReading("LATTICE", forecast.bytes(), forecast.bytes() - 1);
			var primary = plan.descriptor();
			warnings.assertSuffix(primary.id().value(), primary.canonicalAnchorX(), primary.canonicalAnchorZ(), 0, 0, 0, "0.000");
			assertEquals(2, collector.collections());
			assertEquals(3, reads.get());
		}
	}

	@Test
	void wideHandbackLimitsOwnerReportsToPendingCoarseStorageAndReplacesThemOnReadmission() throws Exception {
		var frame = GraphAdmissionFixture.materialFrame(true);
		assertEquals(2_416_017_409L, NativeAdaptivePreparation.censusColumns(frame));
		long n = frame.nodes(), mib = 1L << 20;
		try (var fixture = GraphAdmissionFixture.materialEpoch(true)) {
			var graph = fixture.staged(frame);
			var account = fixture.reservations;
			var owner = Thread.currentThread();
			long unpaid = GraphAdmissionFixture.unpaid(n), pending = unpaid + 320 * mib;
			long free = 1_717_986_919L + pending - mib;
			// Leave just one MiB of the coarse projection unpaid. The remaining graph claim is independent.
			fixture.free.set(8L << 30);
			graph.admit(336 * mib, 16 * mib, unpaid - mib, AdaptiveDrainage.Allocation.RESUME, 0, Long.MAX_VALUE);
			assertEquals(GraphAdmissionFixture.coarse(n) + 336 * mib, account.reserved());
			assertEquals(14 * n, account.settled());
			fixture.free.set(free + 1);
			assertTrue(account.underPressureFor(owner), "no static credit or previous live report");
			int[] workspace = new int[512 * 1024];
			var foreign = new FutureTask<Void>(() -> { fixture.liveWorkspace(workspace); return null; });
			Thread.ofPlatform().start(foreign);
			TestDeadlines.get(foreign, 2, TimeUnit.SECONDS);
			assertTrue(account.underPressureFor(owner), "foreign report ignored");
			fixture.liveWorkspace(workspace);
			assertFalse(account.underPressureFor(owner));
			assertTrue(account.underPressure());
			fixture.free.decrementAndGet();
			assertTrue(account.underPressureFor(owner), "graph allowance cannot fund a second MiB");

			// Even an unchanged reservation starts a fresh reporting window.
			fixture.free.set(8L << 30);
			graph.admit(336 * mib, 16 * mib, unpaid - mib, AdaptiveDrainage.Allocation.RESUME, 0, Long.MAX_VALUE);
			assertEquals(GraphAdmissionFixture.coarse(n) + 336 * mib, account.reserved());
			assertEquals(14 * n, account.settled());
			fixture.free.set(free + 1);
			assertTrue(account.underPressureFor(owner), "no static credit or previous live report");
			assertEquals(1, fixture.collector.collections());
		}
	}

	@Test
	void pointMissStopsAtTheFirstColumnForInterruptWorkCancellationAndRevocation() throws Exception {
		var preset = realistic();
		var samples = new AtomicInteger();
		var map = new AtomicReference<Heightmap>();
		var preparation = new LandmassPreparation(preset, TestContexts.noise(preset), SEED, () -> 2L << 30, () -> {
			var context = CanonicalWorldFixture.context(preset, SEED, (x, z) -> {
				samples.incrementAndGet();
				return Math.abs(x) <= 96 && Math.abs(z) <= 96;
			}, new AtomicInteger());
			map.set(context.generator.getHeightmap());
			return context;
		});
		var plan = preparedInputPlan(preparation);
		var stopped = new AtomicBoolean();
		var checked = new AtomicBoolean();
		// Keep interruption independent of the work flag, unlike PreparationWork.fixed.
		var work = new PreparationWork() {
			@Override public boolean cancelled() { return stopped.get(); }
			@Override public int checkpoint(boolean await) { return 1; }
			@Override public int threadPriority() { return Thread.NORM_PRIORITY - 1; }
		};
		var account = new HeapReservations(new AdmissionCollector(System::nanoTime, () -> {}));
		var options = TerrainBlockSource.class.getDeclaredField("options");
		options.setAccessible(true);
		try (var senior = account.open()) {
			preparation.solveInputForTest(input -> {
				// Take the installed probe after the census handoff. Use cold points so no page hit skips the poll.
				var installed = assertDoesNotThrow(() -> (TerrainBlockSource.Options) options.get(input.blockBase.source()));
				assertNotNull(installed.pointCancelled());
				var grid = new PreparationLattice(0, 0, 4, 3, 3, true);
				byte[] kinds = new byte[9], owned = new byte[9];
				Arrays.fill(kinds, HydrologyInput.LAND);
				Arrays.fill(owned, (byte) 1);
				var sampled = new LatticeSampler.Sampled(new float[9], kinds, owned, new float[9], new float[9], new long[0], 9, 62F, 96);
				var cold = installed.withPages(null);
				try (var source = new TerrainBlockSource(map.get(), grid, sampled, 1, input.control, Thread::new, cold);
				     var mutant = new TerrainBlockSource(map.get(), grid, sampled, 1, input.control, Thread::new,
					     cold.withPointCancellation(() -> Thread.currentThread().isInterrupted() || work.cancelled()))) {
					var point = source.pointSampler();
					samples.set(0);
					Thread.currentThread().interrupt();
					try {
						assertThrows(CancellationException.class, () -> point.height(0, 0));
					} finally {
						Thread.interrupted();
					}
					assertEquals(1, samples.get());
					stopped.set(true);
					assertThrows(CancellationException.class, () -> point.height(1, 0));
					assertEquals(2, samples.get());
					stopped.set(false);
					// The senior fits, but its next growth would not. The live junior must give way.
					senior.admit(1L << 30, 1L << 30, 2L << 30, HeapReservations.Snapshot.EMPTY);
					assertThrows(LandmassPreparation.HeapRefusal.class, () -> point.height(2, 0));
					assertEquals(3, samples.get());
					var missingRevocation = mutant.pointSampler();
					assertThrows(AssertionError.class, () -> assertThrows(LandmassPreparation.HeapRefusal.class,
						() -> missingRevocation.height(2, 0)));
					assertEquals(4, samples.get());
					checked.set(true);
				}
				throw new CancellationException();
			});
			assertInstanceOf(Cancelled.class, preparation.compute(plan, work, null, null, account));
		}
		assertTrue(checked.get());
		assertEquals(0, account.reserved());
	}

	@Test
	void productionGraphCancellationPollDoesNotAcknowledgeSuspension() {
		var preset = realistic();
		var free = new AtomicLong(2L << 30);
		var collector = new AdmissionCollector(System::nanoTime, () -> {});
		var account = new HeapReservations(collector, System::nanoTime, free.get(), free::get);
		var preparation = new LandmassPreparation(preset, TestContexts.noise(preset), SEED, () -> 2L << 30,
			() -> CanonicalWorldFixture.context(preset, SEED, (x, z) -> Math.abs(x) <= 96 && Math.abs(z) <= 96,
				new AtomicInteger()), collector, Origin.EDITOR);
		var descriptor = assertInstanceOf(Resolved.class, preparation.resolve(BlockPos.ZERO, work(() -> false))).descriptor();
		var plan = assertInstanceOf(Plan.class, preparation.plan(descriptor, new Named(FluvialQuality.DRAFT)));
		var probing = new AtomicBoolean();
		var stopped = new AtomicBoolean();
		var work = new PreparationWork() {
			@Override public boolean cancelled() { return stopped.get(); }
			@Override public int threadPriority() { return Thread.NORM_PRIORITY - 1; }
			@Override public int checkpoint(boolean await) {
				assertFalse(await && probing.get(), "the shared cancellation poll cannot park the solve");
				return 1;
			}
		};
		preparation.solveInputForTest(input -> {
			// This small editor graph polls the very same callback as a wide wait on live shortage.
			var graph = assertInstanceOf(AdaptiveDrainage.MaterialAdmission.class, input.adaptiveEpoch.domain().graphAdmission());
			probing.set(true);
			free.set(0);
			assertThrows(LandmassPreparation.HeapRefusal.class, () -> graph.admit(64L << 20, 1L << 20, 0, true));
			stopped.set(true);
			assertThrows(CancellationException.class, () -> graph.admit(64L << 20, 1L << 20, 0, true));
			throw new CancellationException();
		});
		assertInstanceOf(Cancelled.class, preparation.compute(plan, work, null, null, account));
		assertTrue(stopped.get());
	}

	@Test
	void onlyWideGraphProjectionWaitsAndReservesAtTheTwentyPercentBoundary() throws Exception {
		try (var wide = new GraphAdmissionFixture()) {
			wide.admit(true, () -> {
				wide.clock.set(AdmissionCollector.FLOOR_NANOS);
				return false;
			});
			assertEquals(2, wide.collector.collections());
			assertEquals(GraphAdmissionFixture.AFTER, wide.free.get());
			assertEquals(GraphAdmissionFixture.GRAPH, wide.reservations.reserved());
		}

		java.util.function.BooleanSupplier noWait = () -> { throw new AssertionError("unexpected collection wait"); };
		try (var ordinary = new GraphAdmissionFixture(GraphAdmissionFixture.AFTER, Origin.EDITOR)) {
			ordinary.afterCollection = GraphAdmissionFixture.EDITOR_AFTER - 1;
			var refused = assertThrows(LandmassPreparation.HeapRefusal.class, () -> ordinary.admit(false, () -> false));
			var memory = refused.outcome().memory();
			assertEquals(GraphAdmissionFixture.PROJECTION, memory.requiredBytes());
			assertEquals(memory.requiredBytes() - 1, memory.availableBytes());
			assertEquals(2, ordinary.collector.collections(), "one final collection cannot grant a missing byte");
			assertEquals(0, ordinary.clock.get());
		}
		long required = GraphAdmissionFixture.PROJECTION + GraphAdmissionFixture.HELD;
		try (var fixed = new GraphAdmissionFixture(required - 1)) {
			fixed.budget -= GraphAdmissionFixture.HELD; // in the heap by now
			var refused = assertThrows(LandmassPreparation.HeapRefusal.class, () -> fixed.admit(true, noWait));
			assertEquals(required, refused.outcome().memory().requiredBytes());
			assertEquals(1, fixed.collector.collections());
		}
		try (var blocked = new GraphAdmissionFixture(); var other = blocked.reservations.open()) {
			blocked.free.set(GraphAdmissionFixture.AFTER);
			other.admit(1L << 20, 1L << 20, blocked.free.get(), blocked.reservations.snapshot());
			var refused = assertThrows(LandmassPreparation.HeapRefusal.class, () -> blocked.admit(true, noWait));
			assertTrue(refused.outcome().memory().shortage().othersInTheWay());
			assertEquals(1, blocked.collector.collections());
		}
	}

	@Test
	void deferredGraphScratchOnlyOffsetsTheLiveProjection() throws Exception {
		long deferred = 64L << 20;
		try (var fixture = new GraphAdmissionFixture()) {
			fixture.free.set(GraphAdmissionFixture.AFTER - deferred);
			fixture.resumeWithDeferredScratch(deferred);
			assertEquals(GraphAdmissionFixture.GRAPH, fixture.reservations.reserved());
			assertEquals(0L, fixture.reservations.settled());
			assertEquals(1, fixture.collector.collections());
		}
		try (var fixed = new GraphAdmissionFixture(GraphAdmissionFixture.PROJECTION + GraphAdmissionFixture.HELD - 1)) {
			fixed.budget -= GraphAdmissionFixture.HELD;
			assertThrows(LandmassPreparation.HeapRefusal.class, () -> fixed.resumeWithDeferredScratch(deferred));
		}
	}

	@Test
	void validationAdmitsItsIncrementButNextProposalMustPayForGrowth() throws Exception {
		var lattice = new PreparationLattice(0, 0, 8, 257, 257, true);
		long n = 257L * 257;
		long graph = 13L << 20, held = 2L << 20, proofs = 1L << 20;
		long headroom = 32L << 20, reserve = 1_717_986_919L;
		long live = (SolverColumns.INPUT + SolverColumns.SETTLED + 6) * n;
		long increment = 28 * n + 40 * 1033; // validation with no adaptive ports
		long growth = AdaptiveMaterialAdmissionTest.denseProposalGrowth(257);
		// Four full pages and a 513-slot tail. The four directories already existed.
		long pageHeaders = 3 * 32 + 48 + 10 * 32;
		long tailPadding = 9 * 12 + 15; // Nine 4-byte arrays and one byte array, 16-byte alignment.
		assertEquals((3 * 8L + 13) * n + 5 * pageHeaders + tailPadding, growth);
		assertTrue(growth > increment);
		long validation = headroom + graph - held - proofs + increment;
		try (var fixture = new GraphAdmissionFixture(GraphAdmissionFixture.AFTER, Origin.OTHER, lattice)) {
			var budget = fixture.staged(lattice);
			var resume = AdaptiveDrainage.Allocation.RESUME;
			fixture.free.set(reserve + validation - 1);
			var shortfall = assertThrows(LandmassPreparation.HeapRefusal.class,
				() -> budget.admit(graph, held, 6 * n, resume, proofs, increment));
			assertEquals(validation, shortfall.outcome().memory().requiredBytes());
			fixture.free.incrementAndGet();
			budget.admit(graph, held, 6 * n, resume, proofs, increment);
			assertEquals(GraphAdmissionFixture.coarse(n) + graph, fixture.reservations.reserved());
			assertEquals(14 * n, fixture.reservations.settled());

			// Three sparse layers and the floor record have grown beyond the validation window.
			// Before begin() can allocate it the next proposal must restore the whole unpaid balance.
			var next = assertThrows(LandmassPreparation.HeapRefusal.class,
				() -> budget.admit(graph, held, 6 * n, resume, proofs, Long.MAX_VALUE));
			long required = headroom + graph - held - proofs + GraphAdmissionFixture.coarse(n) - live;
			assertEquals(required, next.outcome().memory().requiredBytes());
			assertTrue(required >= validation - increment + growth);
			fixture.free.set(reserve + required);
			budget.admit(graph, held, 6 * n, resume, proofs, Long.MAX_VALUE);
			assertEquals(GraphAdmissionFixture.coarse(n) + graph, fixture.reservations.reserved());
		}
	}

	@Test
	void fixedCorridorTailOnlyOffsetsTheCurrentGrowthProjection() throws Exception {
		var lattice = new PreparationLattice(0, 0, 8, 257, 257, true);
		long mib = 1L << 20, graph = 240 * mib, tail = 124 * mib;
		long free = 1_717_986_919L + 32 * mib + graph + mib - tail;
		try (var fixture = new GraphAdmissionFixture(GraphAdmissionFixture.AFTER, Origin.OTHER, lattice)) {
			var budget = fixture.staged(lattice);
			var charge = new AdaptiveDrainage.IndexCost(221 * mib, tail);
			var resume = AdaptiveDrainage.Allocation.RESUME;
			fixture.free.set(free - 1);
			assertThrows(LandmassPreparation.HeapRefusal.class, () -> budget.admit(graph, 0, 0, resume, 0, mib, charge));
			fixture.free.set(free);
			budget.admit(graph, 0, 0, resume, 0, mib, charge);
			assertEquals(365L * lattice.nodes() + graph, fixture.reservations.reserved());
			assertEquals(14L * lattice.nodes(), fixture.reservations.settled());
			assertTrue(fixture.reservations.underPressureFor(Thread.currentThread()));
			assertFalse(fixture.publicationFits(), "the previous live tail cannot fund a publication grant");
			var realTail = new int[(int) (tail / 4)];
			fixture.liveWorkspace(realTail);
			assertTrue(fixture.reservations.underPressureFor(Thread.currentThread()), "the coarse limit stays at one MiB");
			fixture.liveIndex(realTail);
			assertFalse(fixture.reservations.underPressureFor(Thread.currentThread()), "the separate index grant covers the tail");
			assertTrue(fixture.reservations.underPressure());
			fixture.liveIndex(null);
			assertFalse(fixture.reservations.snapshot().hasLiveWorkspace());
			assertFalse(fixture.reservations.underPressureFor(Thread.currentThread()), "retired before the next checkpoint");
			assertTrue(fixture.reservations.underPressure());
			assertFalse(fixture.publicationFits(), "retirement is private to the owner's scheduler");
			fixture.free.set(GraphAdmissionFixture.AFTER);
			budget.admit(graph, 0, 0, resume, 0, mib, charge);
			fixture.free.set(free);
			assertTrue(fixture.reservations.underPressureFor(Thread.currentThread()), "new grant ended retirement");
		}
	}

	@Test
	void deferredScratchCannotRepayTheDropInFreeHeap() throws Exception {
		long deferred = 64L << 20;
		try (var fixture = new GraphAdmissionFixture(GraphAdmissionFixture.PROJECTION - 1, Origin.EDITOR)) {
			fixture.free.set(GraphAdmissionFixture.EDITOR_AFTER - deferred - 1);
			fixture.clock.set(AdmissionCollector.FLOOR_NANOS);
			var failure = assertThrows(LandmassPreparation.HeapRefusal.class, () -> fixture.resumeWithDeferredScratch(deferred));
			var memory = failure.outcome().memory();
			assertEquals(GraphAdmissionFixture.PROJECTION + GraphAdmissionFixture.HELD, memory.requiredBytes());
			assertEquals(memory.requiredBytes() - 1, memory.availableBytes());
			assertEquals(2, fixture.collector.collections());
		}
	}

	@Test
	void aTightEditorProjectionCanCollectRetiredPagesButStillAcceptsTheExactLimit() throws Exception {
		try (var editor = new GraphAdmissionFixture(GraphAdmissionFixture.AFTER, Origin.EDITOR)) {
			editor.free.set(GraphAdmissionFixture.EDITOR_AFTER);
			// The previous graph has retired but the shared collector's floor has not elapsed.
			editor.clock.set(AdmissionCollector.FLOOR_NANOS / 2);
			editor.admit(false, () -> false);
			editor.admit(false, () -> false);
			assertEquals(2, editor.collector.collections());
			assertEquals(GraphAdmissionFixture.GRAPH, editor.reservations.reserved());
		}
	}

	@Test
	void oneEditorHandoffNeverCollectsTwiceOrCollectsForABlockingPeer() throws Exception {
		try (var editor = new GraphAdmissionFixture(GraphAdmissionFixture.AFTER, Origin.EDITOR)) {
			editor.free.set(GraphAdmissionFixture.EDITOR_AFTER);
			editor.afterCollection = GraphAdmissionFixture.EDITOR_AFTER - 1;
			editor.clock.set(AdmissionCollector.FLOOR_NANOS / 2);
			var refused = assertThrows(LandmassPreparation.HeapRefusal.class, () -> editor.admit(false, () -> false));
			assertEquals(GraphAdmissionFixture.PROJECTION - 1, refused.outcome().memory().availableBytes());
			assertEquals(2, editor.collector.collections(), "initial collection and one for this handoff");
		}
		try (var editor = new GraphAdmissionFixture(GraphAdmissionFixture.AFTER, Origin.EDITOR);
			 var peer = editor.reservations.open(Origin.EDITOR)) {
			editor.free.set(GraphAdmissionFixture.EDITOR_AFTER);
			peer.admitSolve(1L << 20, 1L << 20, 0, 0, editor.free.get(), editor.reservations.snapshot());
			var refused = assertThrows(LandmassPreparation.HeapRefusal.class, () -> editor.admit(false, () -> false));
			assertTrue(refused.outcome().memory().shortage().othersInTheWay());
			assertEquals(1, editor.collector.collections());
		}
	}

	@Test
	void onlyEditorRequestsMayCollectTwiceAtTheSameInstant() throws Exception {
		var preset = realistic();
		preset.rivers().rillsEnabled = false;
		var noises = TestContexts.noise(preset);
		var editor = FluvialPreparationRequest.forEditor(preset, noises, SEED);
		var other = new FluvialPreparationRequest(preset, noises, SEED);
		assertEquals(Origin.EDITOR, editor.origin());
		assertEquals(Origin.OTHER, other.origin());
		try (var play = new GraphAdmissionFixture(GraphAdmissionFixture.AFTER, other.origin());
			 var start = new GraphAdmissionFixture(GraphAdmissionFixture.AFTER, editor.origin())) {
			for (int i = 0; i < 2; i++) {
				play.free.set(GraphAdmissionFixture.AFTER - 1);
				start.free.set(GraphAdmissionFixture.EDITOR_AFTER - 1);
				assertThrows(LandmassPreparation.HeapRefusal.class, () -> play.allocate(AdaptiveDrainage.Allocation.REQUIRED, () -> false));
				start.allocate(AdaptiveDrainage.Allocation.REQUIRED, () -> false);
			}
			assertEquals(1, play.collector.collections());
			assertEquals(3, start.collector.collections());
			assertEquals(0, play.clock.get());
			assertEquals(0, start.clock.get());
		}
	}

	@Test
	void naturalReclamationCoversTheRequiredPageInsideTheCollectionFloor() throws Exception {
		long pending = 268_975_574L;
		try (var fixture = new GraphAdmissionFixture(6_433_878_097L, Origin.OTHER, null,
				owner -> owner.free.set(GraphAdmissionFixture.HEADROOM + pending))) {
			fixture.free.set(GraphAdmissionFixture.HEADROOM + 268_838_673L);
			var graph = fixture.staged(new PreparationLattice(0, 0, 12, 3297, 2913, true));
			long fixed = 3_675_104_683L;
			var scratch = AdaptiveDrainage.Allocation.OPTIONAL;
			assertThrows(LandmassPreparation.HeapRefusal.class, () ->
				graph.admit(fixed - (32L << 20), fixed - pending, 0, scratch, 0, Long.MAX_VALUE));
			assertEquals(0L, fixture.clock.get(), "optional scratch must yield without waiting");
			graph.admit(fixed - (32L << 20), fixed - pending, 0, AdaptiveDrainage.Allocation.REQUIRED, 0, Long.MAX_VALUE);
			assertEquals(fixed - (32L << 20), fixture.reservations.reserved());
			assertTrue(fixture.clock.get() > 0 && fixture.clock.get() < AdmissionCollector.FLOOR_NANOS);
			assertEquals(1, fixture.collector.collections(), "no explicit collection after fixture setup");
		}
	}

	@Test
	void aFrameCanSpendTheFirstWakeupBeforeLockedAdmission() throws Exception {
		var wakes = new AtomicInteger();
		var spent = new AtomicBoolean();
		try (var fixture = new GraphAdmissionFixture(GraphAdmissionFixture.AFTER, Origin.OTHER, null, owner -> {
			wakes.incrementAndGet();
			owner.free.set(GraphAdmissionFixture.AFTER + 3_545_741L);
		})) {
			fixture.allocate(AdaptiveDrainage.Allocation.REQUIRED, () -> {
				// Between the hint and checkProjection, the renderer allocates one frame.
				if (wakes.get() == 1 && spent.compareAndSet(false, true)) fixture.free.addAndGet(-4_194_816L);
				return false;
			});
			assertEquals(2, wakes.get());
			assertEquals(GraphAdmissionFixture.GRAPH, fixture.reservations.reserved());
			assertEquals(1, fixture.collector.collections());
		}
	}

	@Test
	void mandatoryFixedAndBackgroundAdmissionsGetACollectionInsideTheInterval() {
		long max = 4L << 30, required = 338_067_867L;
		var free = new AtomicLong(338_034_764L);
		var calls = new AtomicInteger();
		var collector = new AdmissionCollector(() -> 0L, () -> {
			if (calls.incrementAndGet() > 1) free.set(Origin.OTHER.headroom(max) + required);
		});
		collector.reread(free::get, 1);
		var account = new HeapReservations(collector, () -> 0L, max, free::get, nanos -> fail("fixed budget cannot wait"));
		var preset = realistic();
		var preparation = new LandmassPreparation(preset, TestContexts.noise(preset), SEED, free::get,
			() -> fail("unexpected sampling"), collector, Origin.OTHER);
		var plan = (Plan) preparation.plan(descriptor(preset), new Budget(500_000));
		try (var owner = preparation.new HeapAllowance(plan, account)) {
			owner.admit(required, required - (32L << 20));
			assertEquals(2, calls.get());
			assertEquals(required - (32L << 20), account.reserved());
		}

		long large = 8L << 30, peak = 6_830_901_053L;
		free.set(5_878_324_808L);
		var backgroundCollector = new AdmissionCollector(() -> 0L, () -> free.set(large));
		var backgroundAccount = new HeapReservations(backgroundCollector, () -> 0L, large, free::get, nanos -> fail("nobody waits here"));
		var backgroundPrep = new LandmassPreparation(preset, TestContexts.noise(preset), SEED, free::get,
			() -> fail("unexpected sampling"), backgroundCollector, Origin.OTHER);
		try (var owner = backgroundPrep.new HeapAllowance(plan, backgroundAccount)) {
			owner.requireRouting(new FullModeMemoryForecast.Peak(peak, 0L), new PreparationWork() {
				@Override public boolean background() { return true; }
				@Override public boolean cancelled() { return false; }
				@Override public int checkpoint(boolean await) { return 1; }
				@Override public int threadPriority() { return Thread.MIN_PRIORITY; }
			});
			assertEquals(1, backgroundCollector.collections());
		}
	}

	@ParameterizedTest
	@ValueSource(booleans = {false, true})
	void backgroundWorkIsRefusedBeforeItSamplesWhatItsRoutingCouldNotHold(boolean quick) {
		var game = new PlayHeap(8L << 30);
		game.collection = () -> fail("no collection for background work");
		long reserve = Origin.OTHER.headroom(8L << 30);
		var preparation = CanonicalWorldFixture.preparation(realistic(), SEED, game.freeBytes::get,
			(x, z) -> Math.abs(x) <= 160 && Math.abs(z) <= 160, new AtomicInteger(), game.collector);
		var descriptor = assertInstanceOf(Resolved.class, preparation.resolve(BlockPos.ZERO, work(() -> false))).descriptor();
		var plan = assertInstanceOf(Plan.class, preparation.plan(descriptor, new Named(FluvialQuality.BALANCED),
			quick ? ComputationProfile.FAST : ComputationProfile.STANDARD));
		var background = new AtomicBoolean(true);
		var samples = new AtomicBoolean();
		var work = new PreparationWork() {
			@Override public boolean background() { return background.get(); }
			@Override public boolean cancelled() { return samples.get(); }
			@Override public int checkpoint(boolean await) {
				if (cancelled()) throw new CancellationException();
				return 1;
			}
			@Override public int threadPriority() { return Thread.NORM_PRIORITY - 1; }
		};
		// Each run ends with its first sample.
		java.util.function.Supplier<LandmassPreparation.Computation> run = () -> {
			samples.set(false);
			return preparation.compute(plan, work, progress -> { if (progress.stage() == Stage.SAMPLING) samples.set(true); }, null, game.account);
		};

		game.freeBytes.set(reserve + plan.initialHeapBytes());
		var need = assertInstanceOf(Refused.class, run.get()).memory().need();
		assertFalse(samples.get());
		assertTrue(need.forecast());
		assertTrue(need.bytes() > plan.initialHeapBytes());
		assertFalse(game.account.fits(need));
		game.freeBytes.set(reserve + need.bytes() - 1L);
		assertEquals(need, assertInstanceOf(Refused.class, run.get()).memory().need());
		assertFalse(samples.get());
		game.freeBytes.incrementAndGet();
		assertTrue(game.account.fits(need));
		assertInstanceOf(Cancelled.class, run.get());
		assertTrue(samples.get());

		background.set(false);
		game.freeBytes.set(reserve + plan.initialHeapBytes());
		assertInstanceOf(Cancelled.class, run.get());
		assertTrue(samples.get(), "somebody who waits is not held to an estimate");
		assertEquals(0L, game.account.reserved());
	}

	@Test
	void latticeRefusalDoesNotParkForNaturalReclamationOrRepeatAnUnproductiveCollection() {
		long max = 8L << 30, required = 6_110_538_741L;
		var free = new AtomicLong(max - 1_936_417_736L);
		var collector = new AdmissionCollector(() -> 0L, () -> {});
		var clock = new AtomicLong();
		var account = new HeapReservations(collector, clock::get, max, free::get,
			nanos -> clock.set(AdmissionCollector.INTERVAL_NANOS));
		var preset = realistic();
		var preparation = new LandmassPreparation(preset, TestContexts.noise(preset), SEED, free::get,
			() -> fail("no terrain before admission"), collector, Origin.OTHER);
		var plan = (Plan) preparation.plan(descriptor(preset), new Budget(500_000));
		try (var owner = preparation.new HeapAllowance(plan, account)) {
			var refused = assertThrows(LandmassPreparation.HeapRefusal.class, () -> owner.admitLattice(required));
			assertEquals(4_935_529_937L, refused.outcome().memory().availableBytes());
			assertEquals(0, clock.get());
		}
		free.decrementAndGet();
		try (var next = preparation.new HeapAllowance(plan, account)) {
			assertThrows(LandmassPreparation.HeapRefusal.class, () -> next.admitLattice(5_841_554_116L));
			assertEquals(1, collector.collections());
			assertEquals(0, account.reserved());
		}
	}

	@Test
	void censusNearMissRechecksBothInGameModesAfterOneCollection() {
		long max = 8L << 30, required = 3_197_633_491L, before = 3_181_323_817L;
		long reserve = Origin.OTHER.headroom(max);
		long workspace = required - (32L << 20);
		var preset = realistic();
		var descriptor = descriptor(preset);
		for (var profile : List.of(ComputationProfile.STANDARD, ComputationProfile.FAST)) {
			var clock = new AtomicLong();
			var free = new AtomicLong(reserve + before);
			var collector = new AdmissionCollector(clock::get, () -> free.set(reserve + required));
			var ledger = new HeapReservations(collector, clock::get, max, free::get,
				nanos -> clock.set(AdmissionCollector.INTERVAL_NANOS));
			var preparation = new LandmassPreparation(preset, TestContexts.noise(preset), SEED, free::get,
				() -> { throw new AssertionError("unexpected sampling"); }, collector, Origin.OTHER);
			var plan = assertInstanceOf(Plan.class, preparation.plan(descriptor, new Budget(500_000), profile));
			try (var owner = preparation.new HeapAllowance(plan, ledger)) {
				owner.admit(required, workspace);
				assertEquals(workspace, ledger.reserved());
				assertEquals(1, collector.collections());
				assertEquals(profile.isFast() ? 0L : AdmissionCollector.INTERVAL_NANOS, clock.get());
			}
			assertEquals(0L, ledger.reserved());
		}
	}

	@Test
	void naturalRecoveryNeverAdmitsAOneByteShortfallOrSpendsTheReserve() throws Exception {
		try (var fixture = new GraphAdmissionFixture(GraphAdmissionFixture.AFTER, Origin.OTHER, null, owner -> {
			owner.free.set(GraphAdmissionFixture.AFTER - 1);
			owner.clock.set(AdmissionCollector.INTERVAL_NANOS);
		})) {
			fixture.afterCollection = GraphAdmissionFixture.AFTER - 1;
			fixture.free.addAndGet(-136_900L);
			var refused = assertThrows(LandmassPreparation.HeapRefusal.class, () ->
				fixture.allocate(AdaptiveDrainage.Allocation.REQUIRED, () -> false));
			assertEquals(GraphAdmissionFixture.PROJECTION, refused.outcome().memory().requiredBytes());
			assertEquals(GraphAdmissionFixture.PROJECTION - 1, refused.outcome().memory().availableBytes());
			assertEquals(GraphAdmissionFixture.HELD, fixture.reservations.reserved());
			assertEquals(2, fixture.collector.collections(), "fixture setup and one final in-game collection");
		}
	}

	@Test
	void refusedOptionalScratchPreservesTheNextCorridorAdmission() throws Exception {
		// Exploration at epoch ten. Reproduce the fixed and pending demands without allocating the graph.
		long fixed = 6_436_917_025L, margin = 32L << 20;
		try (var fixture = new GraphAdmissionFixture(fixed)) {
			var graph = fixture.staged(new PreparationLattice(0, 0, 12, 3297, 2913, true));
			long scratch = 3_686_564_811L, pending = 280_923_222L;
			fixture.free.set(GraphAdmissionFixture.HEADROOM + 279_786_209L);
			var refusal = assertThrows(LandmassPreparation.HeapRefusal.class, () -> graph.admit(
				scratch - margin, scratch - pending, 0, AdaptiveDrainage.Allocation.OPTIONAL, 0, Long.MAX_VALUE));
			assertEquals(pending, refusal.outcome().memory().requiredBytes());
			assertEquals(279_786_209L, refusal.outcome().memory().availableBytes());

			long corridor = 5_451_677_529L, growth = 624_463_026L;
			fixture.free.set(GraphAdmissionFixture.HEADROOM + growth);
			graph.admit(corridor - margin, corridor - growth, 0, AdaptiveDrainage.Allocation.RESUME,
				0, Long.MAX_VALUE, new AdaptiveDrainage.IndexCost(107_377_376L, 0));
			assertEquals(corridor - margin, fixture.reservations.reserved());
		}
	}

	@Test
	void repeatedScratchRefusalsKeepTheOriginalBudgetAndPeerSnapshot() throws Exception {
		long mib = 1L << 20, fixed = 6144 * mib, peerBytes = 64 * mib;
		try (var fixture = new GraphAdmissionFixture(fixed); var peer = fixture.reservations.open()) {
			var graph = fixture.staged(new PreparationLattice(0, 0, 8, 257, 257, true));
			// This peer settled after the original reading. A newer snapshot would incorrectly credit it.
			peer.admitSolve(peerBytes, peerBytes, peerBytes, 0, fixed, fixture.reservations.snapshot());
			for (int free : new int[]{500, 400, 300}) {
				fixture.free.set(GraphAdmissionFixture.HEADROOM + free * mib);
				var refused = assertThrows(LandmassPreparation.HeapRefusal.class, () -> graph.admit(
					1024 * mib, 128 * mib, 0, AdaptiveDrainage.Allocation.OPTIONAL, 0, Long.MAX_VALUE));
				assertEquals(free * mib, refused.outcome().memory().availableBytes());
			}

			long workspace = fixed - peerBytes - 32 * mib;
			fixture.free.set(fixed - peerBytes - (workspace - 200 * mib)); // what both hold is gone from the first reading
			var required = AdaptiveDrainage.Allocation.REQUIRED;
			var blocked = assertThrows(LandmassPreparation.HeapRefusal.class, () ->
				graph.admit(workspace + 1, workspace - 200 * mib, 0, required, 0, Long.MAX_VALUE));
			assertTrue(blocked.outcome().memory().shortage().othersInTheWay());
			assertEquals(fixed, blocked.outcome().memory().availableBytes());
			assertEquals(peerBytes, blocked.outcome().memory().shortage().heldByOthers());
			fixture.free.set(GraphAdmissionFixture.HEADROOM + 300 * mib);
			graph.admit(workspace, workspace - 200 * mib, 0, required, 0, Long.MAX_VALUE);
			assertEquals(workspace + peerBytes, fixture.reservations.reserved());
		}
	}

	/** The reading at the start of a solve can be full of garbage, or of a workspace that has ended since. */
	@Test
	void theFirstReadingRisesWithTheHeapButNotByOneByteTooMuch() throws Exception {
		long required = GraphAdmissionFixture.PROJECTION + GraphAdmissionFixture.HELD;
		for (long missing : new long[] {1L, 0L}) {
			try (var fixture = new GraphAdmissionFixture(required - (100L << 20))) {
				fixture.free.set(GraphAdmissionFixture.AFTER);
				fixture.budget = GraphAdmissionFixture.PROJECTION - missing;
				if (missing == 0L) {
					fixture.admit(false, () -> false);
					assertEquals(GraphAdmissionFixture.GRAPH, fixture.reservations.reserved());
				} else {
					var refused = assertThrows(LandmassPreparation.HeapRefusal.class, () -> fixture.admit(false, () -> false));
					assertEquals(required, refused.outcome().memory().requiredBytes());
					assertEquals(required - 1, refused.outcome().memory().availableBytes());
				}
				assertEquals(1, fixture.collector.collections(), "a new reading needs no collection");
			}
		}
	}

	@Test
	void optionalEditorAllocationFallsBackBeforeAnyForcedCollection() throws Exception {
		try (var fixture = new GraphAdmissionFixture(GraphAdmissionFixture.AFTER, Origin.EDITOR)) {
			assertThrows(LandmassPreparation.HeapRefusal.class, () -> fixture.allocate(AdaptiveDrainage.Allocation.OPTIONAL, () -> false));
			assertEquals(1, fixture.collector.collections());
			assertEquals(GraphAdmissionFixture.HELD, fixture.reservations.reserved());
			assertThrows(CancellationException.class, () -> fixture.allocate(AdaptiveDrainage.Allocation.REQUIRED, () -> true));
			assertEquals(1, fixture.collector.collections());
		}
	}

	@Test
	void ordinaryGraphCollectsOnceWithoutWaitingWhenFramesRefillTheHeap() throws Exception {
		try (var fixture = new GraphAdmissionFixture(GraphAdmissionFixture.AFTER, Origin.EDITOR)) {
			fixture.clock.set(AdmissionCollector.FLOOR_NANOS);
			fixture.collector.reread(fixture.free::get, GraphAdmissionFixture.PROJECTION);
			assertEquals(2, fixture.collector.collections());
			fixture.free.addAndGet(-(151L << 20));
			fixture.admit(false, () -> false);
			assertEquals(3, fixture.collector.collections());
			assertEquals(GraphAdmissionFixture.GRAPH, fixture.reservations.reserved());
		}
	}

	@Test
	void wideExitArrayOnlyReducesItsOwnersPendingBytesAndCannotFundPublication() throws Exception {
		try (var fixture = GraphAdmissionFixture.materialEpoch(true)) {
			var account = fixture.reservations;
			var owner = Thread.currentThread();
			fixture.admitMaterial(true);
			int n = 3073 * 3073;
			long pending = GraphAdmissionFixture.unpaid(n) + ((336L - 16) << 20);
			long reserve = 1_717_986_919L;
			int[] exits = new int[n];
			fixture.allocateExits(exits);
			fixture.liveWorkspace(exits);
			try {
				// The initial 34 MiB slack would cover the 32 MiB margin and 1 MiB grant
				// only if publication incorrectly borrowed the owner's live array.
				assertFalse(fixture.publicationFits());
				fixture.free.set(reserve + pending - 4L * n);
				assertTrue(account.underPressureFor(owner));
				fixture.free.incrementAndGet();
				assertFalse(account.underPressureFor(owner));
				assertTrue(account.underPressure());

				fixture.free.set(reserve + pending);
				assertTrue(account.underPressure());
				fixture.free.incrementAndGet();
				assertFalse(account.underPressure());
			} finally {
				fixture.liveWorkspace(null);
			}
		}
	}

	@Test
	void idleCreditExpiresOnlyOnReadmissionAndCannotFundPublication() throws Exception {
		try (var fixture = GraphAdmissionFixture.idleEpoch()) {
			var owner = Thread.currentThread();
			// The next epoch owes the whole workspace without the live material, the graph and the 32 MiB allowance.
			long allowance = 32L << 20, graph = (336L - 16 - 24) << 20;
			long next = GraphAdmissionFixture.unpaid(1L << 20) + graph - GraphAdmissionFixture.IDLE_MATERIAL + allowance;
			int needed = Math.toIntExact(next >> 20);
			fixture.admitIdleEpoch(needed - 24, true);
			assertFalse(fixture.publicationFits());
			var refusal = assertThrows(LandmassPreparation.HeapRefusal.class, () -> fixture.admitIdleEpoch(needed - 24, false));
			assertEquals(next, refusal.outcome().memory().requiredBytes());
			assertFalse(fixture.reservations.underPressureFor(owner));
			fixture.admitIdleEpoch(needed + 26, false);
			// What is pending now is that need without the allowance. Before it was 325 MiB.
			fixture.free.set(1_717_986_919L + next - allowance);
			assertTrue(fixture.reservations.underPressureFor(owner));
			fixture.free.incrementAndGet();
			assertFalse(fixture.reservations.underPressureFor(owner));
			assertTrue(fixture.reservations.underPressure());
		}
	}

	@Test
	void wideEditorCannotCollectAgainAfterUsingTheEarlyCollection() throws Exception {
		try (var fixture = new GraphAdmissionFixture(GraphAdmissionFixture.AFTER, Origin.EDITOR)) {
			fixture.clock.set(AdmissionCollector.FLOOR_NANOS);
			fixture.admit(true, () -> false);
			assertEquals(2, fixture.collector.collections());
			fixture.free.decrementAndGet();
			assertThrows(LandmassPreparation.HeapRefusal.class, () -> fixture.admit(true, () -> false));
			assertEquals(2, fixture.collector.collections());
		}
	}

	@Test
	void firstCandidateRefusalReportsSamplingBeforeItsProgressEvent() {
		var preset = realistic();
		var collector = new AdmissionCollector(System::nanoTime, () -> {});
		var measured = new AtomicLong(8L << 30);
		var account = new HeapReservations(collector, System::nanoTime, measured.get(), measured::get);
		var preparation = CanonicalWorldFixture.preparation(preset, SEED, () -> 512L << 20,
			(x, z) -> Math.abs(x) <= 32 && Math.abs(z) <= 32, new AtomicInteger(), collector);
		var actual = assertInstanceOf(Resolved.class, preparation.resolve(BlockPos.ZERO, work(() -> false))).descriptor();
		var plan = assertInstanceOf(Plan.class, preparation.plan(actual, new Budget(500_000)));
		var stages = new ArrayList<Stage>();
		var active = new AtomicLong();
		var work = new PreparationWork() {
			@Override public int attemptNumber() { return 3; }
			@Override public long parkedNanos() { return 501_000_000L; }
			@Override public long activeNanos() { return active.get(); }
			@Override public boolean cancelled() { return false; }
			@Override public int checkpoint(boolean await) { return 1; }
			@Override public int threadPriority() { return Thread.NORM_PRIORITY - 1; }
		};
		preparation.arrayAdmissionsForTest(candidate -> {
			active.set(3_125_000_000L);
			measured.set(0L);
		});
		try (var warnings = new PreparationDomainsTest.HeapWarnings()) {
			var outcome = preparation.compute(plan, work, event -> stages.add(event.stage()), null, account);
			assertEquals(FailureKind.NOT_ENOUGH_MEMORY, assertInstanceOf(Refused.class, outcome).kind());
			warnings.assertSingleStage("SAMPLING");
			warnings.assertSuffix(actual.id().value(), actual.canonicalAnchorX(), actual.canonicalAnchorZ(), 3, 0, 501, "3.125");
		}
		assertFalse(stages.contains(Stage.SAMPLING));
	}

	@Test
	void actualHeapRefusalPrecedesSamplingAndDoesNotChooseACoarserSpacing() {
		var preset = realistic();
		var heap = new AtomicLong(1);
		var preparation = new LandmassPreparation(preset, TestContexts.noise(preset), SEED, heap::get);
		var plan = assertInstanceOf(Plan.class, preparation.plan(descriptor(preset), new Budget(500_000)));
		var stages = new ArrayList<Stage>();
		var refused = assertInstanceOf(Refused.class, preparation.compute(plan, work(() -> false), event -> stages.add(event.stage())));
		assertEquals(FailureKind.NOT_ENOUGH_MEMORY, refused.kind());
		assertEquals(Scope.MACHINE_OR_SESSION, refused.scope());
		assertEquals(plan.initialHeapBytes(), refused.memory().requiredBytes());
		assertEquals(1, refused.memory().availableBytes());
		assertEquals(plan.rule(), refused.memory().rule());
		assertFalse(stages.contains(Stage.SAMPLING));
		assertEquals(8, plan.initialLattice().spacing());
		assertNoOwnedThreads();
	}

	@Test
	void heapJustUnderTheEstimateIsATypedRefusalAndTheEstimateItselfComputes() {
		var preset = realistic();
		var heap = new AtomicLong(512L << 20);
		var recordRefusedReads = new AtomicBoolean();
		var reachedCensus = new AtomicBoolean();
		var surface = CanonicalWorldFixture.flat((x, z) -> Math.abs(x) <= 32 && Math.abs(z) <= 32);
		var preparation = CanonicalWorldFixture.preparation(preset, SEED, heap::get, (x, z, cell, water) -> {
			if (recordRefusedReads.get() && !reachedCensus.get() && inNativeCensus()) reachedCensus.set(true);
			return surface.apply(x, z, cell, water);
		}, new AtomicInteger());
		var actual = assertInstanceOf(Resolved.class, preparation.resolve(BlockPos.ZERO, work(() -> false))).descriptor();
		var plan = assertInstanceOf(Plan.class, preparation.plan(actual, new Named(FluvialQuality.DRAFT)));
		var admissions = new ArrayList<long[]>();
		var heapAdmissions = new ArrayList<Long>();
		FullModeMemoryForecast.Placement placement;
		var context = CanonicalWorldFixture.context(preset, SEED, (x, z) -> true, new AtomicInteger());
		try {
			placement = FullModeMemoryForecast.Placement.from(context);
		} finally {
			context.close();
		}
		var input = preparation.memoryInput(plan, work(() -> false).checkpoint(true), placement, HeapRegions.NONE);
		var forecast = FullModeMemoryForecast.MODEL.estimate(input);
		preparation.arrayAdmissionsForTest(admissions::add);
		var beforeCensus = new AtomicLong();
		preparation.heapAdmissionsForTest(bytes -> {
			heapAdmissions.add(bytes);
			if (beforeCensus.get() == 0 && StackWalker.getInstance().walk(frames -> frames.anyMatch(frame ->
				frame.getClassName().equals(NativeAdaptivePreparation.class.getName()) && frame.getMethodName().equals("admit")))) {
				beforeCensus.set(bytes);
			}
		});
		var computed = assertInstanceOf(Computed.class, preparation.compute(plan, work(() -> false)));
		// Every admission of the sampling arrays, measured at its call site, charges 365 bytes per node of the
		// lattice it holds; the last one is the completed lattice the solve runs on.
		assertFalse(admissions.isEmpty());
		for (long[] admitted : admissions) {
			long arrays = admitted.length == 3 ? admitted[0] * 365 : Math.max(admitted[0] * 365, 13 * (admitted[3] + admitted[0]));
			assertEquals(arrays, admitted[1], "the arrays of an admission");
		}
		assertEquals(3, admissions.getLast().length);
		assertEquals(computed.lattice().nodes(), admissions.getLast()[0]);
		// The native solve reserves additional workspace after the completed sampling arrays are admitted.
		long estimate = heapAdmissions.stream().mapToLong(Long::longValue).max().orElseThrow();
		for (long required : heapAdmissions) assertTrue(required <= forecast.bytes(), () -> required + " > " + forecast);
		assertTrue(forecast.bytes() - estimate <= forecast.maximumExcessBytes());
		assertTrue(estimate > admissions.getLast()[2]);
		preparation.arrayAdmissionsForTest(null);
		preparation.heapAdmissionsForTest(null);
		// A measured rollback bank can now be larger than the workspace known before
		// census. Pin both boundaries rather than assuming their maxima coincide.
		assertTrue(beforeCensus.get() > 0 && beforeCensus.get() <= estimate);
		heap.set(beforeCensus.get() - 1);
		recordRefusedReads.set(true);
		var under = assertInstanceOf(Refused.class, preparation.compute(plan, work(() -> false)));
		recordRefusedReads.set(false);
		assertEquals(FailureKind.NOT_ENOUGH_MEMORY, under.kind());
		assertEquals(Scope.MACHINE_OR_SESSION, under.scope());
		assertEquals(beforeCensus.get(), under.memory().requiredBytes());
		assertEquals(Kind.NOT_ENOUGH_MEMORY, FluvialPreparationRefusedException.canonical(under, FluvialQuality.DRAFT, 0, 0).kind());
		assertFalse(reachedCensus.get(), "known graph and provider memory must be admitted before exact block sampling");
		if (estimate > beforeCensus.get()) {
			heap.set(estimate - 1);
			var later = assertInstanceOf(Refused.class, preparation.compute(plan, work(() -> false)));
			assertEquals(FailureKind.NOT_ENOUGH_MEMORY, later.kind());
			assertEquals(estimate, later.memory().requiredBytes());
		}
		heap.set(estimate);
		assertEquals(computed.storedFormHash(), assertInstanceOf(Computed.class, preparation.compute(plan, work(() -> false))).storedFormHash());
		assertNoOwnedThreads();
	}

	@Test
	void exactNativeCensusUsesTwoLeafWorkersBeforeOwnershipIsCommitted() {
		var preset = realistic();
		var surface = CanonicalWorldFixture.flat((x, z) -> Math.abs(x) <= 64 && Math.abs(z) <= 64);
		var leaves = ConcurrentHashMap.<Long>newKeySet();
		var pair = new CountDownLatch(2);
		var cancelled = new AtomicBoolean();
		Thread coordinator = Thread.currentThread();
		var preparation = CanonicalWorldFixture.preparation(preset, SEED, () -> 512L << 20, (x, z, cell, water) -> {
			if (!cancelled.get() && leaves.size() < 2 && Thread.currentThread() != coordinator && inNativeCensus()
				&& leaves.add(Thread.currentThread().threadId())) {
				pair.countDown();
				try {
					assertTrue(pair.await(10, TimeUnit.SECONDS), "independent native row bands can be sampled concurrently");
				} catch (InterruptedException stopped) {
					Thread.currentThread().interrupt();
				}
				cancelled.set(true);
			}
			return surface.apply(x, z, cell, water);
		}, new AtomicInteger());
		var descriptor = assertInstanceOf(Resolved.class, preparation.resolve(BlockPos.ZERO, work(() -> false))).descriptor();
		var plan = assertInstanceOf(Plan.class, preparation.plan(descriptor, new Named(FluvialQuality.DRAFT)));
		var work = new PreparationWork() {
			@Override public boolean cancelled() { return cancelled.get(); }
			@Override public int threadPriority() { return Thread.NORM_PRIORITY; }
			@Override public int checkpoint(boolean await) { return 2; }
		};
		var outcome = preparation.compute(plan, work);
		assertEquals(2, leaves.size(), "the exact block census used two distinct leaves");
		assertInstanceOf(Cancelled.class, outcome);
	}

	private static boolean inNativeCensus() {
		return StackWalker.getInstance().walk(frames -> frames.anyMatch(frame ->
			frame.getClassName().startsWith(NativeAdaptiveTerrain.class.getName() + "$Census")
				|| frame.getClassName().equals(NativeAdaptiveCoverage.class.getName())));
	}

	@Test
	void aSolveKeepsItsAdmittedWorkspaceAcrossSuspensionUntilCancellationDrains() throws Exception {
		long mib = 1L << 20;
		var free = new AtomicLong(1000 * mib);
		var account = new HeapReservations(new AdmissionCollector(System::nanoTime, () -> {}), System::nanoTime, free.get(), free::get);
		var preset = realistic();
		var preparation = CanonicalWorldFixture.preparation(preset, SEED, () -> 1000 * mib,
			(x, z) -> Math.abs(x) <= 320 && Math.abs(z) <= 320, new AtomicInteger());
		var descriptor = assertInstanceOf(Resolved.class, preparation.resolve(BlockPos.ZERO, work(() -> false))).descriptor();
		var plan = assertInstanceOf(Plan.class, preparation.plan(descriptor, new Named(FluvialQuality.DRAFT)));
		var solving = new AtomicBoolean();
		var stopped = new AtomicBoolean();
		var suspended = new CountDownLatch(1);
		var resume = new CountDownLatch(1);
		preparation.solveInputForTest(ignored -> solving.set(true));
		PreparationWork pausing = new PreparationWork() {
			@Override public boolean cancelled() { return stopped.get(); }
			@Override public int threadPriority() { return Thread.NORM_PRIORITY - 1; }
			@Override public int checkpoint(boolean await) {
				if (!solving.get()) return 1;
				if (!await) return 0;
				suspended.countDown();
				try {
					assertTrue(TestDeadlines.await(resume, 20, TimeUnit.SECONDS));
				} catch (InterruptedException interrupted) {
					Thread.currentThread().interrupt();
					throw new AssertionError(interrupted);
				}
				return 1;
			}
		};
		var result = new FutureTask<>(() -> preparation.compute(plan, pausing, null, null, account));
		var coordinator = new Thread(result, "RTF-Test-Paused-Solve");
		coordinator.setDaemon(true);
		coordinator.start();
		try {
			assertTrue(TestDeadlines.await(suspended, 20, TimeUnit.SECONDS));
			assertEquals(1, account.live());
			assertTrue(account.settled() > 0, "the sampled inputs are already resident");
			long pending = account.reserved() - account.settled();
			assertTrue(pending > 0, "the remaining solve workspace stays claimed while suspended");
			free.set(200 * mib + pending);
			assertTrue(account.underPressure());
		} finally {
			stopped.set(true);
			resume.countDown();
		}
		assertInstanceOf(Cancelled.class, TestDeadlines.get(result, 20, TimeUnit.SECONDS));
		assertEquals(0, account.live());
		assertFalse(account.underPressure());
	}

	@Test
	void smallNamedPlanCanStartWithLessThanTheWholeCapAndCancelBeforeSamplingArrays() {
		var preset = realistic();
		var heap = new AtomicLong(256L << 20);
		var preparation = CanonicalWorldFixture.preparation(preset, SEED, heap::get,
			(x, z) -> Math.abs(x) <= 32 && Math.abs(z) <= 32, new AtomicInteger());
		var actual = assertInstanceOf(Resolved.class, preparation.resolve(BlockPos.ZERO, work(() -> false))).descriptor();
		var plan = assertInstanceOf(Plan.class, preparation.plan(actual, new Named(FluvialQuality.DRAFT)));
		// The initial coarse estimate is not the complete topology workspace or the entire named node cap.
		heap.set(Math.max(plan.initialHeapBytes(), 160L << 20));
		assertTrue(heap.get() < plan.requiredHeapBytes());
		var stop = new AtomicBoolean();
		var stages = new ArrayList<Stage>();
		var result = preparation.compute(plan, work(stop::get), event -> {
			stages.add(event.stage());
			if (event.stage() == Stage.SAMPLING) stop.set(true);
		});
		assertInstanceOf(Cancelled.class, result);
		assertTrue(stages.contains(Stage.SAMPLING));
		assertEquals(FluvialQuality.BALANCED, preset.fluvialErosion().quality);
		assertNoOwnedThreads();
	}

	@Test
	void publicResolveKeepsFineOnlyUnownedLandAndWaterDistinct() {
		var preset = realistic();
		var closed = new AtomicInteger();
		var small = CanonicalWorldFixture.preparation(preset, SEED, () -> 256L << 20,
			(x, z) -> x == 17 && z == 17, closed);
		var unowned = assertInstanceOf(UnownedLand.class, small.resolve(new BlockPos(17, 0, 17), work(() -> false)));
		assertNull(unowned.closed(), "this LAND point has no fixed-grid component");
		assertInstanceOf(NotLand.class, small.resolve(BlockPos.ZERO, work(() -> false)));
		assertEquals(2, closed.get());

		var fine = CanonicalWorldFixture.preparation(preset, SEED, () -> 256L << 20, LandmassPreparationTest::fineIsland, closed);
		var descriptor = assertInstanceOf(Resolved.class, fine.resolve(new BlockPos(16, 0, 16), work(() -> false))).descriptor();
		assertEquals(LandmassKind.FINE_ONLY, descriptor.canonicalKind().orElseThrow());
		assertEquals(1596, descriptor.coarseLandMask().length);
		var plan = assertInstanceOf(Plan.class, fine.plan(descriptor, new Budget(100_000)));
		assertEquals(new HydrologyBounds(16, 16, 640, 640), plan.identityBounds());
		assertEquals(3, closed.get());
		assertNoOwnedThreads();
	}

	@Test
	void actualPublicComputeSucceedsForSmallCoarseAndFineOnlyFixturesAtOneAndFourWorkers() {
		for (boolean fineOnly : new boolean[] {false, true}) {
			var preset = realistic();
			var closed = new AtomicInteger();
			CanonicalWorldFixture.Land land = fineOnly ? LandmassPreparationTest::fineIsland : (x, z) -> Math.abs(x) <= 96 && Math.abs(z) <= 96;
			// This fixture checks the completed solve; dedicated tests exercise heap refusal.
			var preparation = CanonicalWorldFixture.preparation(preset, SEED, () -> 512L << 20, land, closed);
			BlockPos first = fineOnly ? new BlockPos(16, 0, 16) : BlockPos.ZERO;
			BlockPos second = fineOnly ? new BlockPos(624, 0, 624) : new BlockPos(80, 0, -80);
			var a = assertInstanceOf(Resolved.class, preparation.resolve(first, work(() -> false))).descriptor();
			var b = assertInstanceOf(Resolved.class, preparation.resolve(second, work(() -> false))).descriptor();
			assertEquals(a.id(), b.id());
			assertEquals(a.contentHash(), b.contentHash());
			assertArrayEquals(a.coarseLandMask(), b.coarseLandMask());
			var plan = assertInstanceOf(Plan.class, preparation.plan(a, new Budget(100_000)));
			String reference = null, inputReference = null;
			Thread caller = Thread.currentThread();
			int original = caller.getPriority(), requested = original == 4 ? 3 : 4;
			var levels = new Levels(preset.world().properties.terrainScaler(), preset.world().properties.seaLevel);
			int x0 = second.getX() + 1, z0 = second.getZ() + 2;
			var source = new AtomicReference<BlockBase>();
			preparation.solveInputForTest(input -> {
				FluvialPreparationServiceTest.assertProduction5c5dProfile(input);
				var base = input.blockBase;
				assertNotNull(base);
				assertEquals(input.originX, base.originX());
				assertEquals(input.originZ, base.originZ());
				float[] frame = new float[9];
				base.source().loadFrame(x0, z0, 3, frame);
				for (int z = 0; z < 3; z++) {
					for (int x = 0; x < 3; x++) {
						float raw = levels.water + (.05F + Math.floorMod(x0 + x + z0 + z, 7) / 4096F);
						assertEquals(Float.floatToRawIntBits(raw * levels.worldHeight), Float.floatToRawIntBits(frame[z * 3 + x]));
					}
				}
				source.set(base);
			});
			for (int workers : new int[] {1, 4}) {
				var storedComplete = new AtomicBoolean();
				var outcome = preparation.compute(plan,
					PreparationWork.fixed(workers, requested, () -> false), event -> {
						assertEquals(requested, Thread.currentThread().getPriority());
						if (event.stage() == Stage.STORED_FORM && event.stageProgress() == 1.0) {
							assertFalse(storedComplete.getAndSet(true));
							var base = source.getAndSet(null);
							assertNotNull(base);
							assertThrows(IllegalStateException.class, () -> base.source().height(x0, z0));
						}
						if (event.stage() == Stage.READY) assertTrue(storedComplete.get());
					});
				var result = assertInstanceOf(Computed.class, outcome,
					() -> "fineOnly=" + fineOnly + ", workers=" + workers + ": " + outcome);
				assertTrue(storedComplete.get());
				assertEquals(original, caller.getPriority());
				assertFalse(result.coreResult().empty);
				assertEquals(0, result.coreResult().excludedNodes);
				assertTrue(result.ownership().owns(first.getX(), first.getZ()));
				assertTrue(result.coversBlock(second.getX(), second.getZ()));
				assertTrue(result.timings().coverageMillis() <= result.timings().sampleMillis());
				assertTrue(result.timings().isletDiscoveryMillis() <= result.timings().totalMillis());
				if (reference == null) {
					reference = result.storedFormHash().value();
					inputReference = result.inputContentHash().value();
				} else {
					assertEquals(reference, result.storedFormHash().value());
					assertEquals(inputReference, result.inputContentHash().value());
				}
				assertNoOwnedThreads();
			}
			assertEquals(4, closed.get());
		}
		assertEquals(0, new LandmassPreparation.Timings(1, 2, 3, 4).coverageMillis());
	}

	@Test
	void completeConnectedGrowthSelectsSpacingByNodeBudgetAndNeverByHeap() {
		var preset = realistic();
		var closed = new AtomicInteger();
		var oddPhase = new AtomicBoolean();
		var heap = new AtomicLong(512L << 20);
		var preparation = CanonicalWorldFixture.preparation(preset, SEED, heap::get, (x, z) -> {
			if (x % 8 != 0 || z % 8 != 0) oddPhase.set(true);
			return Math.abs(x) <= 32 && Math.abs(z) <= 32 || x >= 0 && x <= 1024 && z >= 16 && z <= 32;
		}, closed);
		var descriptor = assertInstanceOf(Resolved.class, preparation.resolve(BlockPos.ZERO, work(() -> false))).descriptor();
		var plan = assertInstanceOf(Plan.class, preparation.plan(descriptor, new Budget(7000)));
		assertEquals(8, plan.initialLattice().spacing());
		assertFalse(plan.initialEstimateContainsBlock(1024, 24));
		oddPhase.set(false);
		var sampled = new LandmassPreparation.PreparedInputReuse() {
			@Override
			public LandmassPreparation.PreparedInput restore(LandmassPreparation.PreparedInputRequest request,
				LandmassPreparation.PreparedInputAdmission admission) {
				return null;
			}

			@Override
			public void sampled(LandmassPreparation.PreparedInputRequest request, LandmassPreparation.PreparedInput input) {
				var lattice = input.lattice();
				assertEquals(12, lattice.spacing());
				assertEquals(1, input.attempts(), "the fixed-16 extent rules out the 8-block candidate before allocation");
				assertEquals(0, input.growthSteps());
				assertTrue(lattice.maxX() >= 1024);
				int tip = (24 - lattice.originZ()) / lattice.spacing() * lattice.width() + (1008 - lattice.originX()) / lattice.spacing();
				assertEquals(HydrologyInput.LAND, input.kind()[tip]);
				assertTrue(input.owned()[tip] != 0);
				assertTrue(oddPhase.get(), "the accepted candidate samples the 12-block phase");
			}
		};
		var capped = preparation.compute(plan, work(() -> false), null, sampled);
		var grown = assertInstanceOf(Computed.class, capped, capped::toString);
		assertEquals(12, grown.lattice().spacing());
		assertTrue(grown.coversBlock(1024, 24));

		var fullPlan = assertInstanceOf(Plan.class, preparation.plan(descriptor, new Budget(100_000)));
		var outcome = preparation.compute(fullPlan, work(() -> false));
		var result = assertInstanceOf(Computed.class, outcome, outcome::toString);
		assertEquals(8, result.lattice().spacing());
		assertEquals(1, result.samplingAttempts());
		assertEquals(0, result.growthSteps());
		assertTrue(result.coversBlock(1024, 24));
		assertTrue(result.ownership().owns(1008, 24));

		oddPhase.set(false);
		heap.set(plan.initialHeapBytes());
		var refusal = assertInstanceOf(Refused.class, preparation.compute(plan, work(() -> false)));
		assertEquals(FailureKind.NOT_ENOUGH_MEMORY, refusal.kind());
		assertEquals(Scope.MACHINE_OR_SESSION, refusal.scope());
		assertTrue(refusal.memory().requiredBytes() > heap.get());
		assertFalse(oddPhase.get(), "heap failure must not advance to the 12-block candidate");
		assertEquals(4, closed.get());
		assertNoOwnedThreads();
	}

	@Test
	void coldSamplingSkipsTheFineLatticeRejectedByResolvedGrowth() throws FluvialPreparationRefusedException {
		var preset = realistic();
		preset.fluvialErosion().quality = FluvialQuality.DRAFT;
		preset.rivers().rillsEnabled = false;
		CanonicalWorldFixture.Land land = (x, z) -> x == 0 && z >= 0 && z <= 16
			|| z == 16 && x >= 0 && x <= 13_752
			|| x == 16 && z >= 16 && z <= 13_744;
		var preparation = CanonicalWorldFixture.preparation(preset, SEED, () -> 1L << 30, land, new AtomicInteger());
		TerrainSurfaceSampler terrain = (x, z, sample) -> sample.set(1, land.land(x, z) ? 1 : 0, .25F, .5F, 0, 0);
		var plan = PreparationDomains.discoverCanonical(FluvialNeighborAnchorSampler.none(), terrain, BlockPos.ZERO,
			BlockPos.ZERO, SEED, IslandDomainFingerprint.from(preset), preparation, FluvialQuality.DRAFT, 1, () -> false).plans().getFirst();

		// The east tip needs one extra strip at spacing 8, taking 3,073,009 nodes to 3,185,201, past DRAFT's cap.
		assertEquals(8, plan.initialLattice().spacing());
		var expected = new PreparationLattice(-192, -192, 12, 1185, 1185, true);
		assertEquals(expected, plan.coverageLattice());
		var admissions = new ArrayList<Long>();
		preparation.arrayAdmissionsForTest(admitted -> admissions.add(admitted[0]));
		var sampled = new AtomicReference<LandmassPreparation.PreparedInput>();
		var reuse = new LandmassPreparation.PreparedInputReuse() {
			@Override
			public LandmassPreparation.PreparedInput restore(LandmassPreparation.PreparedInputRequest request,
				LandmassPreparation.PreparedInputAdmission admission) {
				return null;
			}

			@Override
			public void sampled(LandmassPreparation.PreparedInputRequest request, LandmassPreparation.PreparedInput input) {
				sampled.set(input);
				throw new CancellationException("Stop before the native solve");
			}
		};
		var outcome = preparation.compute(plan, work(() -> false), null, reuse);
		assertFalse(admissions.isEmpty());
		for (long nodes : admissions) assertEquals(expected.nodes(), nodes, "only the accepted lattice may request arrays");
		assertInstanceOf(Cancelled.class, outcome, outcome::toString);
		var input = sampled.get();
		assertNotNull(input);
		assertEquals(expected, input.lattice());
		assertEquals(2, input.attempts(), "the stored candidate ordinal includes the rejected fine lattice");
		assertEquals(2, input.landNodes());
		// Neither arm at coordinate 16 falls on the 12-block grid. Only the two points on x = 0 remain.
		var levels = new Levels(preset.world().properties.terrainScaler(), preset.world().properties.seaLevel);
		for (int z : new int[] {0, 12}) {
			int node = (z - expected.originZ()) / expected.spacing() * expected.width() - expected.originX() / expected.spacing();
			assertEquals(HydrologyInput.LAND, input.kind()[node]);
			assertTrue(input.owned()[node] != 0);
			assertEquals((levels.water + (.05F + z % 7 / 4096F)) * levels.worldHeight, input.elevation()[node]);
		}
	}

	@Test
	void disconnectedFineIsletOutsideTheMainlandEstimateComputesIndependently() {
		var preset = realistic();
		var closed = new AtomicInteger();
		// The disconnected strip includes the material grid's z = 64 row and avoids the 256-block identity rows.
		var preparation = CanonicalWorldFixture.preparation(preset, SEED, () -> 512L << 20,
			(x, z) -> Math.abs(x) <= 32 && Math.abs(z) <= 32 || x >= 160 && x <= 1024 && z >= 16 && z <= 80, closed);
		var mainland = assertInstanceOf(Resolved.class, preparation.resolve(BlockPos.ZERO, work(() -> false))).descriptor();
		var nearTip = assertInstanceOf(Resolved.class, preparation.resolve(new BlockPos(160, 0, 16), work(() -> false))).descriptor();
		var farTip = assertInstanceOf(Resolved.class, preparation.resolve(new BlockPos(1024, 0, 16), work(() -> false))).descriptor();
		assertNotEquals(mainland.id(), farTip.id());
		assertEquals(LandmassKind.FINE_ONLY, farTip.canonicalKind().orElseThrow());
		assertEquals(nearTip.id(), farTip.id());
		assertEquals(nearTip.contentHash(), farTip.contentHash());
		assertArrayEquals(nearTip.coarseLandMask(), farTip.coarseLandMask());

		var budget = new Budget(100_000);
		var mainlandPlan = assertInstanceOf(Plan.class, preparation.plan(mainland, budget));
		assertFalse(mainlandPlan.initialEstimateContainsBlock(1024, 16));
		var mainlandOutcome = preparation.compute(mainlandPlan, work(() -> false));
		var mainlandResult = assertInstanceOf(Computed.class, mainlandOutcome, mainlandOutcome::toString);
		assertFalse(mainlandResult.ownership().owns(160, 16));
		assertFalse(mainlandResult.ownership().owns(1024, 16));

		var isletPlan = assertInstanceOf(Plan.class, preparation.plan(farTip, budget));
		var isletOutcome = preparation.compute(isletPlan, work(() -> false));
		var isletResult = assertInstanceOf(Computed.class, isletOutcome, isletOutcome::toString);
		assertTrue(isletResult.coversBlock(1024, 16));
		assertTrue(isletResult.ownership().owns(160, 16));
		assertTrue(isletResult.ownership().owns(1024, 16));
		assertEquals(0, isletResult.coreResult().excludedNodes);
		assertEquals(1, isletResult.samplingAttempts());
		assertEquals(5, closed.get());
		assertNoOwnedThreads();
	}

	@Test
	void incompleteFineDiscoveryAtTheFixedLimitsIsTheOneWorldRefusalWithItsDetailKept() {
		var preset = realistic().forNewWorld();
		var closed = new AtomicInteger();
		var preparation = CanonicalWorldFixture.preparation(preset, SEED, () -> 256L << 20,
			(x, z) -> x == 16 && z >= 0 && z <= 160_544, closed);
		var failure = assertInstanceOf(Refused.class, preparation.resolve(new BlockPos(16, 0, 0), work(() -> false)));
		// Review B delta md3: land over the fixed limits has one refusal, whichever limit this resolve met first.
		assertEquals(FailureKind.TOO_LARGE, failure.kind());
		assertEquals(LandmassPreparation.OVER_LIMIT_MESSAGE, failure.message());
		// Review B M1: the production limits are fixed, so the flood's extent is a property of the world, not of this session.
		assertEquals(Scope.WORLD, failure.scope());
		assertEquals(CanonicalLandmassResolver.IncompleteReason.EXTENT, failure.fineDiscovery().reason(), "kept as a diagnostic");
		assertEquals(16, failure.fineDiscovery().x());
		assertEquals(0, failure.fineDiscovery().z());
		assertEquals(CanonicalLandmassResolver.Limits.PRODUCTION, failure.identityLimits());
		assertEquals(1, closed.get());
		var tooWide = encodedDescriptor(preset, LandmassKind.COARSE,
			new long[] {HydrologyDomainDescriptor.pack(-400, 0), HydrologyDomainDescriptor.pack(400, 0)});
		var world = assertInstanceOf(Refused.class, preparation.plan(tooWide, new Budget(100_000)));
		assertEquals(FailureKind.TOO_LARGE, world.kind());
		assertEquals(LandmassPreparation.OVER_LIMIT_MESSAGE, world.message());
		assertEquals(Scope.WORLD, world.scope());
		assertNotNull(world.identityLimits());
		assertNull(world.fineDiscovery());
	}

	@Test
	void aDetailedPlanCanBeUsedByAnEqualBalancedShapingSnapshotWithoutReplanning() {
		var detailed = realistic();
		detailed.fluvialErosion().quality = FluvialQuality.DETAILED;
		detailed.fluvialErosion().maximumComputedIslands = 5;
		var closed = new AtomicInteger();
		CanonicalWorldFixture.Land land = (x, z) -> Math.abs(x) <= 96 && Math.abs(z) <= 96;
		var first = CanonicalWorldFixture.preparation(detailed, SEED, () -> 256L << 20, land, closed);
		var descriptor = assertInstanceOf(Resolved.class, first.resolve(BlockPos.ZERO, work(() -> false))).descriptor();
		var plan = assertInstanceOf(Plan.class, first.plan(descriptor, new Named(FluvialQuality.DETAILED)));
		var balanced = detailed.copy();
		balanced.fluvialErosion().quality = FluvialQuality.BALANCED;
		balanced.fluvialErosion().maximumComputedIslands = 1;
		var second = CanonicalWorldFixture.preparation(balanced, SEED, () -> 256L << 20, land, closed);
		var result = assertInstanceOf(Computed.class, second.compute(plan, work(() -> false)));
		assertEquals(new Named(FluvialQuality.DETAILED), plan.rule());
		assertEquals(plan.initialLattice(), result.lattice());
		assertEquals(2, closed.get());
		balanced.fluvialErosion().lakeAmount = 2.0;
		assertThrows(IllegalStateException.class, () -> second.compute(plan, work(() -> false)), "shaping edits must still invalidate the snapshot");
	}

	/** Room that a solve gave back between two epochs could go to another workspace, and the solve would be lost with all it has done. */
	@Test
	void aSolveHoldsTheRoomOfItsEpochsUntilItsPublication() {
		var preparation = smallPreparedInputFixture();
		var plan = preparedInputPlan(preparation);
		var account = new HeapReservations(new AdmissionCollector(System::nanoTime, () -> {}));
		var stage = new AtomicReference<Stage>();
		record Step(Stage stage, long requiredBytes, long reservedBytes) {}
		var steps = new ArrayList<Step>();
		preparation.heapAdmissionsForTest(required -> {
			if (stage.get().compareTo(Stage.EVOLUTION) >= 0) steps.add(new Step(stage.get(), required, account.reserved()));
		});
		assertInstanceOf(Computed.class, preparation.compute(plan, work(() -> false), progress -> stage.set(progress.stage()), null, account));
		var falls = new ArrayList<Step>();
		for (int i = 1; i < steps.size(); i++) {
			// Parts of a few pages come and go.
			if (steps.get(i).reservedBytes < steps.get(i - 1).reservedBytes - (1L << 20)) falls.add(steps.get(i));
		}
		assertEquals(1, falls.size(), falls::toString);
		var publication = falls.getFirst();
		assertEquals(Stage.STORED_FORM, publication.stage);
		for (var step : steps.subList(steps.indexOf(publication), steps.size())) {
			assertTrue(step.reservedBytes <= publication.reservedBytes + (1L << 20), () -> "asks for more after giving it back: " + step);
		}
		var least = steps.stream().filter(step -> step.stage == Stage.EVOLUTION).mapToLong(Step::requiredBytes).min().orElseThrow();
		assertTrue(least < publication.requiredBytes, "no step of the evolution needs less than the publication: this shows nothing");
		assertEquals(0L, account.reserved());
	}

	@Test
	void aSolveAsksForTheRegionsThatItsColumnsFill() {
		var preparation = smallPreparedInputFixture();
		var plan = preparedInputPlan(preparation);
		int nodes = plan.initialLattice().nodes();
		// A column with four bytes a node is more than half of such a region.
		var regions = new HeapRegions(8L * nodes);
		var stage = new AtomicReference<Stage>();
		var most = List.of(new java.util.EnumMap<Stage, Long>(Stage.class), new java.util.EnumMap<Stage, Long>(Stage.class));
		for (int i = 0; i < 2; i++) {
			var run = most.get(i);
			preparation.heapAdmissionsForTest(required -> run.merge(stage.get(), required, Math::max));
			assertInstanceOf(Computed.class, preparation.compute(plan, work(() -> false), progress -> stage.set(progress.stage()), null,
				new PlayHeap(1L << 30, i * regions.regionBytes()).account));
		}
		long always = SolverColumns.input(nodes, regions) + SolverColumns.settled(nodes, regions) - (long) (SolverColumns.INPUT + SolverColumns.SETTLED) * nodes;
		assertEquals(7L * (4L * nodes - 20L), always);
		for (var at : List.of(Stage.CONDITIONING, Stage.EVOLUTION, Stage.STORED_FORM)) {
			long more = most.get(1).get(at) - most.get(0).get(at);
			assertTrue(more >= always, () -> at + " asks for " + more + " bytes more");
		}
	}

	@Test
	void anAdmittedPreparedInputHitSkipsSamplingAndPreservesBothHashes() {
		var preparation = smallPreparedInputFixture();
		var plan = preparedInputPlan(preparation);
		var saved = new AtomicReference<LandmassPreparation.PreparedInput>();
		var sampled = new AtomicInteger();
		var reuse = new LandmassPreparation.PreparedInputReuse() {
			@Override
			public LandmassPreparation.PreparedInput restore(LandmassPreparation.PreparedInputRequest request,
				LandmassPreparation.PreparedInputAdmission admission) throws java.io.IOException {
				var value = saved.get();
				if (value == null) return null;
				admission.admit(value.lattice(), 0);
				return copyPreparedInput(value);
			}

			@Override
			public void sampled(LandmassPreparation.PreparedInputRequest request, LandmassPreparation.PreparedInput input) {
				sampled.incrementAndGet();
				saved.set(copyPreparedInput(input));
			}
		};
		var cold = assertInstanceOf(Computed.class, preparation.compute(plan, work(() -> false), null, reuse));
		var warm = assertInstanceOf(Computed.class, preparation.compute(plan, work(() -> false), null, reuse));
		assertEquals(1, sampled.get(), "an admitted prepared-input hit skips the sampler");
		assertEquals(cold.inputContentHash(), warm.inputContentHash());
		assertEquals(cold.storedFormHash(), warm.storedFormHash());
	}

	@Test
	void preparedInputsWithoutAdmissionUseTheColdPath() {
		var preparation = smallPreparedInputFixture();
		var plan = preparedInputPlan(preparation);
		var saved = new AtomicReference<LandmassPreparation.PreparedInput>();
		var sampled = new AtomicInteger();
		var reuse = new LandmassPreparation.PreparedInputReuse() {
			@Override
			public LandmassPreparation.PreparedInput restore(LandmassPreparation.PreparedInputRequest request,
				LandmassPreparation.PreparedInputAdmission admission) {
				return saved.get();
			}

			@Override
			public void sampled(LandmassPreparation.PreparedInputRequest request, LandmassPreparation.PreparedInput input) {
				sampled.incrementAndGet();
				saved.set(copyPreparedInput(input));
			}
		};
		var first = assertInstanceOf(Computed.class, preparation.compute(plan, work(() -> false), null, reuse));
		var second = assertInstanceOf(Computed.class, preparation.compute(plan, work(() -> false), null, reuse));
		assertEquals(2, sampled.get(), "unadmitted prepared inputs fall back to the sampler");
		assertEquals(first.storedFormHash(), second.storedFormHash());
	}

	@Test
	void invalidEpochPreservesTheCrossingDiagnosticForExploration() throws ReflectiveOperationException {
		var preparation = smallPreparedInputFixture();
		var plan = preparedInputPlan(preparation);
		var cause = new AdaptiveDrainage.Refusal(AdaptiveDrainage.Reason.UNCERTIFIED_CROSSING,
			"invalid exact adaptive crossing " + new AdaptiveDrainage.Crossing(0, 0, 2, 0, 1.0F, false));
		var constructor = ErosionSolver.InvalidEpoch.class.getDeclaredConstructor(int.class, Round6Contracts.Stage.class, RuntimeException.class);
		constructor.setAccessible(true);
		var epoch = constructor.newInstance(0, Round6Contracts.Stage.FLOW, cause);
		preparation.solveInputForTest(input -> { throw epoch; });
		var refused = assertInstanceOf(Refused.class, preparation.compute(plan, work(() -> false)));
		assertEquals(FailureKind.ADAPTIVE_SUPPORT_UNCERTIFIED, refused.kind());
		assertEquals(Scope.MACHINE_OR_SESSION, refused.scope());
		assertTrue(refused.reproducible());
		assertEquals(cause.reason().name() + ": " + cause.getMessage(), refused.preparation().coreReason());
	}

	@Test
	void uncertifiedTerminalIsAnAdaptiveSessionRefusalOnAnEnclosedIsland() {
		var preparation = smallPreparedInputFixture();
		var plan = preparedInputPlan(preparation);
		preparation.solveInputForTest(input -> {
			assertEquals(HydrologyInput.BoundaryMode.OWNED_DIVIDE, input.boundaryMode);
			throw new AdaptiveDrainage.Refusal(AdaptiveDrainage.Reason.UNCERTIFIED_TERMINAL, "missing receiver station");
		});
		var refused = assertInstanceOf(Refused.class, preparation.compute(plan, work(() -> false)));
		assertEquals(FailureKind.ADAPTIVE_SUPPORT_UNCERTIFIED, refused.kind());
		assertEquals(Scope.MACHINE_OR_SESSION, refused.scope());
		var failure = FluvialPreparationRefusedException.canonical(refused, FluvialQuality.DRAFT, 0, 0);
		assertEquals(Kind.ADAPTIVE_SUPPORT_UNCERTIFIED, failure.kind());
		assertEquals(Scope.MACHINE_OR_SESSION, failure.scope());
		assertNull(failure.border());
		assertEquals("UNCERTIFIED_TERMINAL: missing receiver station", failure.coreReason());
		assertTrue(failure.getMessage().contains(failure.coreReason()));
		FluvialPreparationRefusalsTest.assertTranslation(failure, failure);
	}

	@Test
	void quickOmitsFullOnlyColumnsForPlanningSamplingAndGrowth() {
		var preparation = smallPreparedInputFixture();
		var standard = preparedInputPlan(preparation);
		var fast = assertInstanceOf(Plan.class, preparation.plan(standard.descriptor(), standard.rule(), ComputationProfile.FAST));
		var lattice = standard.initialLattice();
		var grown = new PreparationLattice(lattice.originX(), lattice.originZ(), lattice.spacing(),
			lattice.width() + 64, lattice.height(), true);
		assertEquals(-284L * standard.rule().nodeBudget(), fast.requiredHeapBytes() - standard.requiredHeapBytes());
		assertEquals(-284L * lattice.nodes(), fast.initialHeapBytes() - standard.initialHeapBytes());
		assertEquals(-284L * grown.nodes(), fast.growthHeapBytes(lattice, grown) - standard.growthHeapBytes(lattice, grown));
		var admissions = new java.util.ArrayList<long[]>();
		preparation.arrayAdmissionsForTest(admissions::add);
		var owner = new LandmassOwnership(fast.descriptor(), (x, z, sample) -> { throw new AssertionError(); }, () -> false);
		try (var heap = preparation.new HeapAllowance(fast, new HeapReservations(new AdmissionCollector(System::nanoTime, () -> {})))) {
			heap.sampled(lattice, owner);
			heap.growth(lattice, grown, 0, owner);
		}
		assertEquals(81L * lattice.nodes(), admissions.getFirst()[1]);
		assertEquals(81L * grown.nodes(), admissions.getLast()[1]);
	}

	private static long withoutDeltas(LongSupplier forecast) {
		String deltas = "rtf.fluvial.deltas", given = System.getProperty(deltas);
		try {
			System.setProperty(deltas, "false");
			return forecast.getAsLong();
		} finally {
			if (given == null) System.clearProperty(deltas);
			else System.setProperty(deltas, given);
		}
	}

	@Test
	@ResourceLock(Resources.SYSTEM_PROPERTIES)
	void aQuickSolveAsksForWhatItsForecastFindsInTheMask() {
		int half = 1200;
		var preset = realistic();
		CanonicalWorldFixture.Surface surface = (x, z, cell, water) -> {
			// A wall around a hollow that is too deep for a breach.
			double middle = Math.hypot(x, z) / half, wall = 1.0 - 2.0 * Math.abs(middle - 0.5);
			cell.height = water + (float) (Math.max(0.04, 0.04 + 0.4 * wall) + Math.floorMod(x + z, 7) / 4096.0);
			boolean dry = Math.max(Math.abs(x), Math.abs(z)) <= half;
			if (!dry) cell.height = water - .02F;
			return dry;
		};
		var preparation = CanonicalWorldFixture.preparation(preset, SEED, () -> 1L << 30, surface, new AtomicInteger());
		var descriptor = assertInstanceOf(Resolved.class, preparation.resolve(BlockPos.ZERO, work(() -> false))).descriptor();
		var plan = assertInstanceOf(Plan.class, preparation.plan(descriptor, new Named(FluvialQuality.BALANCED), ComputationProfile.FAST));
		FullModeMemoryForecast.Placement placement;
		var context = CanonicalWorldFixture.context(preset, SEED, surface, new AtomicInteger());
		try {
			placement = FullModeMemoryForecast.Placement.from(context);
		} finally {
			context.close();
		}
		var regions = HeapRegions.NONE;
		long before = 0L;
		for (int run = 0; run < 2; run++) {
			var most = new AtomicLong();
			preparation.heapAdmissionsForTest(required -> most.accumulateAndGet(required, Math::max));
			var computed = assertInstanceOf(Computed.class, preparation.compute(plan, work(() -> false), progress -> {}, null,
				new PlayHeap(1L << 30, regions.regionBytes()).account));
			int lakes = computed.coreResult().stored.vectors.lakeCount, nodes = computed.lattice().nodes();
			assertTrue(lakes > 0);
			var input = preparation.memoryInput(plan, work(() -> false).checkpoint(true), placement, regions);
			long asked = most.get(), reserved = FullModeWorkspace.quick(input, computed.lattice());
			long forecast = withoutDeltas(() -> FullModeWorkspace.quick(input, computed.lattice()));
			assertTrue(asked <= forecast, () -> asked + " bytes asked for, " + forecast + " foreseen");
			// The mask cannot tell which lake beds will dry. The forecast allows every donor's discharge to survive
			// the last resize, but a solve only allocates the map on retreat. Keep the original margin for land and lakes.
			int land = LandCounts.reach(plan.descriptor(), computed.lattice());
			int slots = HashCommon.arraySize(land, Hash.DEFAULT_LOAD_FACTOR);
			long retreat = RiverPieces.STARTS.on() ? dischargeBytes(slots, regions) + dischargeBytes(slots / 2, regions) : 0;
			assertTrue(forecast - asked - retreat < 1L << 20, () -> "only " + asked + " bytes asked for, " + forecast
				+ " foreseen including " + retreat + " for retreat");
			// No river comes to this coast, but the mask does not show that: the forecast has room for one delta.
			assertTrue(reserved >= forecast && reserved <= forecast + RiverDeltas.mostBytes(computed.lattice().spacing()));
			assertTrue(reserved <= FullModeMemoryForecast.MODEL.estimate(input).bytes());
			// The input and the state have nine columns with four bytes a node during a traversal, and the routing has three.
			assertTrue(asked - before >= 12 * regions.end(4L * nodes), () -> "no more than " + asked + " bytes asked for");
			// A column with four bytes a node is more than half of such a region.
			regions = new HeapRegions(8L * nodes);
			before = asked;
		}
	}

	private static long dischargeBytes(int slots, HeapRegions regions) {
		// The int keys and float discharges both have a slot for the zero key.
		return regions.array(Integer.BYTES * (slots + 1L)) + regions.array(Float.BYTES * (slots + 1L));
	}

	@Test
	void fastRefusesIncompleteLatticesWithoutDecidingTheWorld() {
		var preparation = smallPreparedInputFixture();
		var standard = preparedInputPlan(preparation);
		var plan = assertInstanceOf(Plan.class, preparation.plan(standard.descriptor(), standard.rule(), ComputationProfile.FAST));
		assertEquals(ComputationProfile.STANDARD, standard.profile());
		assertEquals(ComputationProfile.FAST, plan.profile());
		assertEquals(standard.initialLattice(), plan.initialLattice());
		var lattice = plan.initialLattice();
		var cut = new PreparationLattice(lattice.originX(), lattice.originZ(), lattice.spacing(), lattice.width(), lattice.height(), false);
		var reuse = new LandmassPreparation.PreparedInputReuse() {
			@Override
			public LandmassPreparation.PreparedInput restore(LandmassPreparation.PreparedInputRequest request,
				LandmassPreparation.PreparedInputAdmission admission) throws java.io.IOException {
				admission.admit(cut, 0);
				int nodes = cut.nodes();
				return new LandmassPreparation.PreparedInput(cut, new float[nodes], new byte[nodes], new byte[nodes],
					new float[nodes], new float[nodes], new long[0], 0, 63.0F, 192, HydrologyInput.BoundaryMode.LEGACY_CUT,
					0, 1, List.of(), new LandmassPreparation.SubgridStats(0, 0, 0));
			}
		};
		preparation.solveInputForTest(input -> fail("an incomplete lattice reached the solver"));
		var refused = assertInstanceOf(Refused.class, preparation.compute(plan, work(() -> false), null, reuse));
		assertEquals(FailureKind.ISLAND_NOT_ENCLOSED, refused.kind());
		assertEquals(Scope.MACHINE_OR_SESSION, refused.scope());
		var oversized = assertInstanceOf(Refused.class, preparation.plan(plan.descriptor(), new Budget(1), plan.profile()));
		assertEquals(FailureKind.TOO_LARGE_FOR_BUDGET, oversized.kind());
		assertEquals(Scope.MACHINE_OR_SESSION, oversized.scope());
	}

	@Test
	void fastNativePreparationUsesThePresetRunoffProfile() {
		var preset = realistic();
		preset.fluvialErosion().runoffProfile = FluvialRunoffProfile.CLIMATE_REDISTRIBUTED_V1;
		var preparation = CanonicalWorldFixture.preparation(preset, SEED, () -> 256L << 20,
			(x, z) -> Math.abs(x) <= 96 && Math.abs(z) <= 96, new AtomicInteger());
		var standard = preparedInputPlan(preparation);
		var plan = assertInstanceOf(Plan.class, preparation.plan(standard.descriptor(), standard.rule(), ComputationProfile.FAST));
		preparation.solveInputForTest(input -> assertNotNull(input.climateRunoff, "FAST must use the selected climate controls"));
		var solved = assertInstanceOf(Computed.class, preparation.compute(plan, work(() -> false)));
		assertEquals(ComputationProfile.FAST, plan.profile());
		assertInstanceOf(ClimateRunoffControls.Receipt.class, solved.coreResult().statistics.get("climateRunoff"));
	}

	@Test
	void geometryUsesTheRemainingGrantAndPeersLoseTheSampleCreditAtHandoff() {
		var preparation = smallPreparedInputFixture();
		var computed = assertInstanceOf(Computed.class, preparation.compute(preparedInputPlan(preparation), work(() -> false)));
		long mib = 1L << 20;
		long retained = RemainingWorkspace.productBytes(computed) + computed.memberBytes() + RemainingWorkspace.preparationBytes(computed);
		long phase = retained + 8 * mib;
		var account = new HeapReservations(new AdmissionCollector(System::nanoTime, () -> {}));
		try (var grant = new CommitGrant(); var peer = account.open()) {
			var solve = account.open();
			solve.admitSolve(phase, phase, 2 * mib, 0, phase, account.snapshot());
			solve.parts(4 * mib, 4 * mib, 0, 0, phase + 4 * mib, account.snapshot());
			var before = account.snapshot();
			assertEquals(2 * mib, account.settled());
			grant.take(solve, computed);
			assertEquals(0, account.settled());
			assertTrue(grant.coversGeometry(12 * mib));
			solve.parts(0, 0, 0, 0, 0, before);
			assertTrue(grant.coversGeometry(8 * mib));
			assertFalse(grant.coversGeometry(8 * mib + 1));
			assertThrows(HeapReservations.Shortage.class, () -> peer.admit(2 * mib, 2 * mib, phase + mib, before));
		}
		assertEquals(0, account.reserved());
	}

	private static LandmassPreparation smallPreparedInputFixture() {
		return CanonicalWorldFixture.preparation(realistic(), SEED, () -> 256L << 20,
			(x, z) -> Math.abs(x) <= 96 && Math.abs(z) <= 96, new AtomicInteger());
	}

	private static Plan preparedInputPlan(LandmassPreparation preparation) {
		var descriptor = assertInstanceOf(Resolved.class, preparation.resolve(BlockPos.ZERO, work(() -> false))).descriptor();
		return assertInstanceOf(Plan.class, preparation.plan(descriptor, new Budget(100_000)));
	}

	private static LandmassPreparation.PreparedInput copyPreparedInput(LandmassPreparation.PreparedInput input) {
		return new LandmassPreparation.PreparedInput(input.lattice(), input.elevation().clone(), input.kind().clone(), input.owned().clone(),
			input.erodibility().clone(), input.rain().clone(), input.riverContinents().clone(), input.landNodes(), input.seaLevel(),
			input.unitsPerNormalized(), input.boundaryMode(), input.growthSteps(), input.attempts(), input.geometryArtifacts(), input.subgridStats());
	}

	@Test
	void legacyRefusalProjectionPreservesTypedDetailsAndScope() {
		var border = Refused.of(FluvialPreparationRefusedException.islandNotEnclosed(-83, 117));
		assertEquals(Kind.ISLAND_NOT_ENCLOSED, border.preparation().kind());
		assertEquals(new FluvialPreparationRefusedException.Border(-83, 117), border.preparation().border());
		var excluded = Refused.of(FluvialPreparationRefusedException.landExcluded(37));
		assertEquals(37, excluded.preparation().excludedNodes());
		assertEquals(Scope.WORLD, excluded.preparation().scope());
		var empty = Refused.of(FluvialPreparationRefusedException.noCoastalBasin("fixture reason"));
		assertEquals("fixture reason", empty.preparation().coreReason());
		var memory = Refused.of(FluvialPreparationRefusedException.notEnoughMemory(FluvialQuality.BALANCED, 915, 400, FluvialQuality.DRAFT));
		assertEquals(Scope.MACHINE_OR_SESSION, memory.scope());
		assertEquals(new FluvialPreparationRefusedException.Memory(FluvialQuality.BALANCED, 915, 400, FluvialQuality.DRAFT), memory.preparation().memory());
		TerrainSurfaceSampler split = (x, z, output) -> {
			boolean first = x >= -128 && x <= 128, second = x >= 160 && x <= 320;
			output.set(1, Math.abs(z) <= 128 && (first || second) ? 1 : 0, 0.25F, 0.5F, second ? 1 : 0, -2);
		};
		var guard = assertThrows(IslandDomainResolver.OceanGuardBandException.class,
			() -> new IslandDomainResolver(IslandDomainResolver.Config.production()).resolve(new IslandDomainResolver.Request(SEED,
				new IslandDomainFingerprint("1".repeat(64)), 0, 0, split, () -> false, ignored -> {})));
		var guarded = Refused.of(FluvialPreparationRefusedException.oceanGuardBandUnproved(guard));
		assertEquals(new FluvialPreparationRefusedException.GuardBand(256, 0, 16), guarded.preparation().guardBand());
		for (Kind kind : Kind.values()) {
			var mapped = Refused.of(new FluvialPreparationRefusedException(kind, "fixture"));
			assertEquals(kind.name(), mapped.kind().name());
			assertEquals(mapped.preparation().scope(), mapped.scope());
		}
	}

	private static LandmassPreparation.Resolution concurrentResolve(LandmassPreparation preparation, CountDownLatch entered, boolean cancel) {
		Thread caller = Thread.currentThread();
		var stopped = new AtomicBoolean();
		PreparationWork work = new PreparationWork() {
			@Override public boolean cancelled() { return stopped.get(); }
			@Override public int checkpoint(boolean await) { assertSame(caller, Thread.currentThread()); return 1; }
			@Override public int threadPriority() { return Thread.NORM_PRIORITY - 1; }
		};
		return preparation.resolve(BlockPos.ZERO, work, event -> {
			assertSame(caller, Thread.currentThread());
			if (event.stage() == Stage.DOMAIN && event.stageProgress() == 0.0) {
				entered.countDown();
				try {
					assertTrue(TestDeadlines.await(entered, 10, TimeUnit.SECONDS));
				} catch (InterruptedException interrupted) {
					Thread.currentThread().interrupt();
					throw new AssertionError(interrupted);
				}
				if (cancel) stopped.set(true);
			}
		});
	}

	private static Preset realistic() {
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		return preset;
	}
	private static boolean fineIsland(int x, int z) {
		return x >= 16 && x <= 640 && z >= 16 && z <= 640 && !(x % 256 == 0 && z % 256 == 0);
	}
	private static Preset ocean() {
		var preset = realistic();
		preset.world().controlPoints.shallowOcean = Float.MAX_VALUE;
		return preset;
	}
	private static PreparationWork work(java.util.function.BooleanSupplier cancelled) {
		return PreparationWork.fixed(1, Thread.NORM_PRIORITY - 1, cancelled);
	}
	static HydrologyDomainDescriptor descriptor(Preset preset) {
		return resolveFixture(SEED, IslandDomainFingerprint.from(preset));
	}
	private static HydrologyDomainDescriptor resolveFixture(long seed, IslandDomainFingerprint fingerprint) {
		TerrainSurfaceSampler point = (x, z, out) -> out.set(1, Math.abs(x) <= 32 && Math.abs(z) <= 32 ? 1 : 0, 0.25F, 0.5F, 0, 0);
		return new CanonicalLandmassResolver().resolveContaining(new IslandDomainResolver.Request(seed, fingerprint, 0, 0, point,
			() -> false, ignored -> {})).orElseThrow();
	}
	private static HydrologyDomainDescriptor encodedDescriptor(Preset preset, LandmassKind kind, long[] nodes) {
		long[] mask = nodes.clone();
		Arrays.sort(mask);
		long canonical = Arrays.stream(mask).boxed().min(raccoonman.reterraforged.world.worldgen.hydrology.domain.NearestCoarseLand::compareSigned).orElseThrow();
		int spacing = kind.spacing(), x = HydrologyDomainDescriptor.unpackX(canonical) * spacing, z = HydrologyDomainDescriptor.unpackZ(canonical) * spacing;
		int minX = Arrays.stream(mask).mapToInt(node -> HydrologyDomainDescriptor.unpackX(node) * spacing).min().orElseThrow();
		int maxX = Arrays.stream(mask).mapToInt(node -> HydrologyDomainDescriptor.unpackX(node) * spacing).max().orElseThrow();
		int minZ = Arrays.stream(mask).mapToInt(node -> HydrologyDomainDescriptor.unpackZ(node) * spacing).min().orElseThrow();
		int maxZ = Arrays.stream(mask).mapToInt(node -> HydrologyDomainDescriptor.unpackZ(node) * spacing).max().orElseThrow();
		var exact = new HydrologyBounds(minX, minZ, maxX, maxZ);
		var land = kind == LandmassKind.COARSE ? exact.expand(spacing) : exact;
		var sampling = land.expand(2 * spacing);
		var fingerprint = IslandDomainFingerprint.from(preset);
		long[] empty = new long[0];
		long hash = HydrologyDomainIntegrity.hash(SEED, fingerprint.value(), kind.identityVersion(), x, z, land, sampling, spacing, 16, 2, mask, empty, empty);
		return new HydrologyDomainDescriptor(HydrologyDomainId.create(SEED, fingerprint, x, z, kind.identityVersion()), SEED, fingerprint,
			kind.identityVersion(), x, z, land, sampling, spacing, 16, 2, mask, empty, empty, hash);
	}
	private static void assertNoOwnedThreads() {
		assertEquals(List.of(), Thread.getAllStackTraces().keySet().stream()
			.filter(thread -> thread.isAlive() && (thread.getName().startsWith("RTF-Landmass") || thread.getName().startsWith("RTF-Fluvial-Preparation-Sampling")))
			.map(Thread::getName).toList());
	}
}
