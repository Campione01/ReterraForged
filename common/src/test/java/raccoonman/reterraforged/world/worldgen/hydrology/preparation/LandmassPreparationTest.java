package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.SpawnType;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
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
			assertInstanceOf(Cancelled.class, first.get(15, TimeUnit.SECONDS));
			assertInstanceOf(NotLand.class, second.get(15, TimeUnit.SECONDS));
			var both = new CountDownLatch(2);
			var third = callers.submit(() -> concurrentResolve(preparation, both, false));
			var fourth = callers.submit(() -> concurrentResolve(preparation, both, false));
			assertInstanceOf(NotLand.class, third.get(15, TimeUnit.SECONDS));
			assertInstanceOf(NotLand.class, fourth.get(15, TimeUnit.SECONDS));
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
		assertTrue(named.requiredHeapBytes() > 512L << 20);
		assertTrue(named.initialHeapBytes() < 112L << 20);
		assertEquals((FluvialQuality.DRAFT.nodeBudget() - (long) named.initialLattice().nodes()) * 370,
			named.requiredHeapBytes() - named.initialHeapBytes());
		var initial = named.initialLattice();
		var grown = new PreparationLattice(initial.originX(), initial.originZ(), initial.spacing(), initial.width() + 64, initial.height(), true);
		assertTrue(named.growthHeapBytes(initial, grown) > named.initialHeapBytes());
		// A growth step holds both ground arrays or the grown lattice's full arrays (370 bytes per node), whichever is more.
		assertEquals(Math.max((long) grown.nodes() * 370, 13L * (initial.nodes() + grown.nodes())) - (long) initial.nodes() * 370,
			named.growthHeapBytes(initial, grown) - named.initialHeapBytes());
		assertTrue(named.growthHeapBytes(initial, grown) <= named.requiredHeapBytes());
		for (int budget : new int[] {250_000, 500_000, 1_000_000, 2_000_000}) {
			var plan = assertInstanceOf(Plan.class, preparation.plan(descriptor, new Budget(budget)));
			assertEquals((96L << 20) + 32 + 49L * 2400 + 370L * budget, plan.requiredHeapBytes());
			assertEquals(PreparationLattice.coverageCandidate(plan.identityBounds(), budget, 8).orElseThrow(), plan.initialLattice());
		}
		assertEquals(FluvialQuality.BALANCED, preset.fluvialErosion().quality);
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
		var heap = new AtomicLong(256L << 20);
		var preparation = CanonicalWorldFixture.preparation(preset, SEED, heap::get,
			(x, z) -> Math.abs(x) <= 32 && Math.abs(z) <= 32, new AtomicInteger());
		var actual = assertInstanceOf(Resolved.class, preparation.resolve(BlockPos.ZERO, work(() -> false))).descriptor();
		var plan = assertInstanceOf(Plan.class, preparation.plan(actual, new Named(FluvialQuality.DRAFT)));
		var admissions = new ArrayList<long[]>();
		preparation.arrayAdmissionsForTest(admissions::add);
		var computed = assertInstanceOf(Computed.class, preparation.compute(plan, work(() -> false)));
		// Every admission of the sampling arrays, measured at its call site, charges 370 bytes per node of the
		// lattice it holds; the last one is the completed lattice the solve runs on.
		assertFalse(admissions.isEmpty());
		for (long[] admitted : admissions) {
			long arrays = admitted.length == 3 ? admitted[0] * 370 : Math.max(admitted[0] * 370, 13 * (admitted[3] + admitted[0]));
			assertEquals(arrays, admitted[1], "the arrays of an admission");
		}
		assertEquals(3, admissions.getLast().length);
		assertEquals(computed.lattice().nodes(), admissions.getLast()[0]);
		// The estimate is the largest requirement the computation admits, read from the admissions, not from a refusal.
		long estimate = Math.max(plan.initialHeapBytes(), admissions.stream().mapToLong(admitted -> admitted[2]).max().orElseThrow());
		preparation.arrayAdmissionsForTest(null);
		heap.set(estimate - 1);
		var under = assertInstanceOf(Refused.class, preparation.compute(plan, work(() -> false)));
		assertEquals(FailureKind.NOT_ENOUGH_MEMORY, under.kind());
		assertEquals(Scope.MACHINE_OR_SESSION, under.scope());
		assertEquals(estimate, under.memory().requiredBytes());
		assertEquals(Kind.NOT_ENOUGH_MEMORY, FluvialPreparationRefusedException.canonical(under, FluvialQuality.DRAFT, 0, 0).kind());
		heap.set(estimate);
		assertEquals(computed.storedFormHash(), assertInstanceOf(Computed.class, preparation.compute(plan, work(() -> false))).storedFormHash());
		assertNoOwnedThreads();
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
					assertTrue(resume.await(20, TimeUnit.SECONDS));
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
			assertTrue(suspended.await(20, TimeUnit.SECONDS));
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
		assertInstanceOf(Cancelled.class, result.get(20, TimeUnit.SECONDS));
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
			(x, z) -> x >= 16 && x <= 128 && z >= 16 && z <= 128, closed);
		var unowned = assertInstanceOf(UnownedLand.class, small.resolve(new BlockPos(32, 0, 32), work(() -> false)));
		assertNotNull(unowned.closed());
		assertTrue(unowned.closed().areaBlocksSquared() < 400_000);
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
			var preparation = CanonicalWorldFixture.preparation(preset, SEED, () -> 256L << 20, land, closed);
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
				var result = assertInstanceOf(Computed.class, preparation.compute(plan,
					PreparationWork.fixed(workers, requested, () -> false), event -> {
						assertEquals(requested, Thread.currentThread().getPriority());
						if (event.stage() == Stage.STORED_FORM && event.stageProgress() == 1.0) {
							assertFalse(storedComplete.getAndSet(true));
							var base = source.getAndSet(null);
							assertNotNull(base);
							assertThrows(IllegalStateException.class, () -> base.source().height(x0, z0));
						}
						if (event.stage() == Stage.READY) assertTrue(storedComplete.get());
					}));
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
		var heap = new AtomicLong(256L << 20);
		var preparation = CanonicalWorldFixture.preparation(preset, SEED, heap::get, (x, z) -> {
			if (x % 8 != 0 || z % 8 != 0) oddPhase.set(true);
			return Math.abs(x) <= 32 && Math.abs(z) <= 32 || x >= 0 && x <= 1024 && z >= 16 && z <= 32;
		}, closed);
		var descriptor = assertInstanceOf(Resolved.class, preparation.resolve(BlockPos.ZERO, work(() -> false))).descriptor();
		var plan = assertInstanceOf(Plan.class, preparation.plan(descriptor, new Budget(7000)));
		assertEquals(8, plan.initialLattice().spacing());
		assertFalse(plan.initialEstimateContainsBlock(1024, 24));
		var result = assertInstanceOf(Computed.class, preparation.compute(plan, work(() -> false)));
		assertEquals(12, result.lattice().spacing());
		assertEquals(1, result.samplingAttempts(), "D11 knows the whole fixed-16 extent before allocating an 8-block candidate");
		assertEquals(0, result.growthSteps());
		assertTrue(result.coversBlock(1024, 24));
		assertTrue(result.ownership().owns(1008, 24));
		assertTrue(oddPhase.get(), "the accepted candidate actually samples a 12-block phase");

		oddPhase.set(false);
		heap.set(plan.initialHeapBytes());
		var refusal = assertInstanceOf(Refused.class, preparation.compute(plan, work(() -> false)));
		assertEquals(FailureKind.NOT_ENOUGH_MEMORY, refusal.kind());
		assertEquals(Scope.MACHINE_OR_SESSION, refusal.scope());
		assertTrue(refusal.memory().requiredBytes() > heap.get());
		assertFalse(oddPhase.get(), "heap failure must not advance to the 12-block candidate");
		assertEquals(3, closed.get());
		assertNoOwnedThreads();
	}

	@Test
	void attachedWholeIsletOutsideTheInitialEstimateAnd768ClipIsComputed() {
		var preset = realistic();
		var closed = new AtomicInteger();
		var preparation = CanonicalWorldFixture.preparation(preset, SEED, () -> 256L << 20,
			(x, z) -> Math.abs(x) <= 32 && Math.abs(z) <= 32 || z == 16 && x >= 160 && x <= 1024, closed);
		var mainland = assertInstanceOf(Resolved.class, preparation.resolve(BlockPos.ZERO, work(() -> false))).descriptor();
		var farIslet = assertInstanceOf(Resolved.class, preparation.resolve(new BlockPos(1024, 0, 16), work(() -> false))).descriptor();
		assertEquals(mainland.id(), farIslet.id());
		assertEquals(mainland.contentHash(), farIslet.contentHash());
		assertArrayEquals(new long[] {HydrologyDomainDescriptor.pack(0, 0)}, farIslet.coarseLandMask());
		var plan = assertInstanceOf(Plan.class, preparation.plan(mainland, new Budget(20_000)));
		assertFalse(plan.initialEstimateContainsBlock(1024, 16));
		var result = assertInstanceOf(Computed.class, preparation.compute(plan, work(() -> false)));
		assertTrue(result.coversBlock(1024, 16));
		assertTrue(result.ownership().owns(1024, 16));
		assertEquals(0, result.coreResult().excludedNodes);
		assertEquals(1, result.samplingAttempts());
		assertEquals(3, closed.get());
		assertNoOwnedThreads();
	}

	@Test
	void incompleteFineDiscoveryAtTheFixedLimitsIsTheOneWorldRefusalWithItsDetailKept() {
		var preset = realistic();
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
					assertTrue(entered.await(10, TimeUnit.SECONDS));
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
	private static HydrologyDomainDescriptor descriptor(Preset preset) {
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
