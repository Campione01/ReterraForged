package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntFunction;

import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.data.worldgen.preset.settings.ContinentType;
import raccoonman.reterraforged.data.worldgen.preset.settings.SpawnType;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialPreparationOptions;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialWorldPolicy;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyBounds;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainId;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainIntegrity;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialTransportTestBootstrap;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FullModePreparationEstimate.Estimate;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FullModePreparationEstimate.Publication;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FullModePreparationEstimate.Schedule;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FullModePreparationEstimate.SurfaceBasis;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FullModePreparationEstimate.WallSeconds;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FullModePreparationEstimate.Workload;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.NativeEvolutionFixture;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RunoffProfile;

@NativeEvolutionFixture
class FullModePreparationEstimateTest {
	private static final PreparationLattice REFERENCE = new PreparationLattice(-2496, -5376, 12, 3297, 2913, true);

	@Test
	void otherProgramsMakeTheWorkLongerOnlyWhereTheyCrowdTheWorkers() {
		var quiet = new WallSeconds(80, 120, 170);
		assertEquals(quiet, quiet.beside(0.0, 32, 16));
		assertEquals(quiet, quiet.beside(0.5, 32, 16), "half the processors still hold every worker");
		assertEquals(new WallSeconds(80, 240, 290), quiet.beside(0.75, 32, 16), "eight processors for sixteen workers");
		assertEquals(new WallSeconds(80, 360, 410), quiet.beside(1.0, 32, 16), "never more than three times");
		assertEquals(quiet, quiet.beside(1.0, 32, 1));
	}

	@Test
	void wideNativeEstimateAccountsForLandBeyondTheHeightPrefixEachEpoch() {
		var lattice = new PreparationLattice(-8640, -16320, 16, 2905, 2917, true);
		var work = new Workload(lattice, OptionalLong.of(15_352), 256, OptionalLong.empty());
		var runoff = RunoffProfile.CLIMATE_REDISTRIBUTED_V1;
		var model = FullModePreparationEstimate.schedule(work, 30, runoff, 16, FluvialQuality.BALANCED);
		var wall = model.estimate().wallSeconds();
		assertTrue(wall.low() < 7692.742 && wall.high() > 7692.742);
		assertEquals(7692.742, wall.central(), 0.1 * 7692.742);
		assertEquals(185.645, model.evolution() / 30, 1);
		var shorter = FullModePreparationEstimate.schedule(work, 15, runoff, 16, FluvialQuality.BALANCED);
		assertEquals(model.publication(), shorter.publication());
		assertEquals(model.setup(), shorter.setup());
		assertEquals(model.evolution(), 2 * shorter.evolution());
	}

	@Test
	void runtimeIslandReplacesTheInnerOverallWeightButRetainsEachStageFraction() throws Exception {
		FluvialTransportTestBootstrap.bootstrap();
		var quality = FluvialQuality.DRAFT;
		var preset = FluvialPreparationServiceTest.canonicalRequest(quality, false).preset();
		var prep = CanonicalWorldFixture.preparation(preset, 42, () -> 2L << 30,
			(x, z) -> Math.abs(x) <= 32 && Math.abs(z) <= 32, new AtomicInteger());
		var work = PreparationWork.fixed(1, Thread.NORM_PRIORITY, () -> false);
		var identity = (LandmassPreparation.Resolved) prep.resolve(BlockPos.ZERO, work);
		var plan = (LandmassPreparation.Plan) prep.plan(identity.descriptor(), new LandmassPreparation.Named(quality));
		var effective = prep.effectiveSettings(quality.nodeBudget()).effective();
		var events = new ArrayList<FluvialPreparationProgress>();
		var reporter = FullModeProgress.forLandmass(plan, effective, 1, events::add);
		for (double fraction : new double[] {0.05, 1.0}) {
			reporter.accept(new FluvialPreparationProgress(1, 1, FluvialPreparationProgress.Stage.CONDITIONING,
				fraction, 0.95, 0, -1));
		}
		assertEquals(0.05, events.getFirst().stageProgress());
		assertEquals(1.0, events.getLast().stageProgress());
		assertTrue(events.getLast().totalProgress() > events.getFirst().totalProgress());
		var editor = FullModePreparationEstimate.schedule(Workload.fromPlan(plan), effective.round6().landscapeAge(),
			effective.runoffProfile(), 1, quality);
		double remaining = (editor.evolution() + editor.publication()) * editor.estimate().wallSeconds().unmeasuredSeconds() / editor.total();
		assertEquals(Math.max(1000L, Math.round(remaining * 1000)), events.getLast().estimatedRemainingMillis());
		assertEquals(Math.round(remaining * 1000), events.getFirst().suffixMillis());
		reporter.accept(new FluvialPreparationProgress(1, 1, FluvialPreparationProgress.Stage.READY, 1, 1, 1000, 0));
		assertEquals(2, events.size(), "the keeper still has to publish the island");
	}

	@Test
	void wideHeightPrefixChargesSetupAndEachEpochOnlyAboveCapacity() {
		var lattice = new PreparationLattice(-8640, -16320, 16, 2905, 2917, true);
		// 8,192 coarse points fill 2 GiB of float heights. Hold proof work fixed across the boundary.
		double millionColumns = 256.0 * 256 / 1_000_000;
		for (int workers : new int[] {16, 8}) {
			for (var quality : List.of(FluvialQuality.BALANCED, FluvialQuality.DETAILED)) {
				IntFunction<Schedule> schedule = points -> FullModePreparationEstimate.schedule(
					new Workload(lattice, OptionalLong.of(points), 256, OptionalLong.of(1_000_000)),
					30, RunoffProfile.CLIMATE_REDISTRIBUTED_V1, workers, quality);
				var below = schedule.apply(8191);
				var full = schedule.apply(8192);
				var above = schedule.apply(8193);
				assertEquals(below.setup(), full.setup());
				assertEquals(below.evolution(), full.evolution());
				double setupRate = workers == 16 ? 1 : 359.7293741 / 292.5559795;
				double epochRate = workers == 16 ? 1 : 53.68117155 / 47.4319658;
				if (quality == FluvialQuality.DETAILED) {
					setupRate *= 129.28125 / 124.5546875;
					epochRate *= 11.984375 / 11.015625;
				}
				assertEquals(millionColumns * 0.662 * setupRate, above.setup() - full.setup(), 1e-9);
				assertEquals(millionColumns * 0.328 * epochRate, (above.evolution() - full.evolution()) / 30, 1e-9);
			}
		}
	}

	@Test
	void equalLandCountsOnlyExceedTheSmallerPrefixOnTheWideSideOfTheLimit() {
		var ordinary = new PreparationLattice(0, 0, 16, 2905, 2889, true);
		var wide = new PreparationLattice(0, 0, 16, 2905, 2890, true);
		for (var grid : List.of(ordinary, wide)) {
			IntFunction<Schedule> schedule = points -> FullModePreparationEstimate.schedule(
				new Workload(grid, OptionalLong.of(points), 256, OptionalLong.of(1_000_000)),
				30, RunoffProfile.CLIMATE_REDISTRIBUTED_V1, 16, FluvialQuality.BALANCED);
			var full = schedule.apply(8192);
			var above = schedule.apply(8193);
			boolean large = grid == wide;
			assertEquals(large, full.estimate().workload().frameColumns() > NativeAdaptiveDrainage.LINEAR_PIN_LIMIT);
			assertEquals(large, above.setup() > full.setup());
			assertEquals(large, above.evolution() > full.evolution());
		}
	}

	@Test
	void heightPrefillRequiresACompleteBandBeforeAnyMaskOrAreaDiscount() {
		var full = new PreparationLattice(0, 0, 1, 49_152, 19_201, true);
		var partial = new PreparationLattice(0, 0, 16, 3073, 1201, true);
		var wide = new PreparationLattice(0, 0, 16, 3073, 3073, true);
		for (int spacing : new int[] {256, 128}) {
			assertHeightRereads(full, spacing, 4000, 0);
			assertHeightRereads(partial, spacing, 4000, 4000);
			// Same 49,153 columns across, but a wide frame retains a 2 GiB height prefix.
			assertHeightRereads(wide, spacing, 9000, spacing == 256 ? 808 : 0);
		}
	}

	private static void assertHeightRereads(PreparationLattice grid, int spacing, int points, int exposedPoints) {
		var mask = new long[points];
		for (int i = 0; i < points; i++) mask[i] = HydrologyDomainDescriptor.pack(i % 100, i / 100);
		// Hold proof work fixed so that only height rereads change setup and evolution.
		var evaluations = OptionalLong.of(1_000_000);
		var empty = new Workload(grid, OptionalLong.of(0), spacing, evaluations);
		var land = new Workload(grid, OptionalLong.of(points), spacing, evaluations);
		var climate = RunoffProfile.CLIMATE_REDISTRIBUTED_V1;
		var quality = FluvialQuality.BALANCED;
		var baseline = FullModePreparationEstimate.schedule(empty, 30, climate, 16, quality);
		var counts = FullModePreparationEstimate.schedule(land, 30, climate, 16, quality);
		double millionColumns = (double) exposedPoints * spacing * spacing / 1_000_000;
		assertEquals(millionColumns * 0.662, counts.setup() - baseline.setup(), 1e-9);
		assertEquals(millionColumns * 0.328 * 30, counts.evolution() - baseline.evolution(), 1e-9);
		assertEquals(counts, FullModePreparationEstimate.schedule(land, 30, climate, 16, quality, mask));
	}

	@Test
	void partlyOccupiedCoastPagesConsumeWholeOrdinaryHeightSlotsInRowOrder() {
		var grid = new PreparationLattice(-256, -256, 16, 1537, 2065, true);
		// Interior corners occupy 96 x 128 pages. One final shoreline point touches
		// two existing pages and two new pages, each contributing one quadrant.
		var points = new long[95 * 127 + 1];
		int n = 0;
		for (int x = 0; x < 95; x++) for (int z = 0; z < 127; z++) {
			points[n++] = HydrologyDomainDescriptor.pack(x, z);
		}
		points[n] = HydrologyDomainDescriptor.pack(0, 127);
		var input = new Workload(grid, OptionalLong.of(points.length), 256, OptionalLong.empty());
		var climate = RunoffProfile.CLIMATE_REDISTRIBUTED_V1;
		var simple = FullModePreparationEstimate.schedule(input, 30, climate, 16, FluvialQuality.BALANCED);
		var spatial = FullModePreparationEstimate.schedule(input, 30, climate, 16, FluvialQuality.BALANCED, points);
		assertEquals(0.032768 * 0.662, spatial.setup() - simple.setup(), 1e-9);
		assertEquals(0.032768 * 0.328 * 30, spatial.evolution() - simple.evolution(), 1e-9);
		assertEquals(simple.publication(), spatial.publication());
	}

	@Test
	void ordinaryPlanChargesCoastPagesBeyondTheHeightPrefix() {
		FluvialTransportTestBootstrap.bootstrap();
		var quality = FluvialQuality.BALANCED;
		var request = FluvialPreparationServiceTest.canonicalRequest(quality, false);
		var preset = request.preset();
		var prep = new LandmassPreparation(preset, request.noises(), request.worldSeed(), () -> 2L << 30,
			() -> fail("planning and estimation must not open a terrain context"));
		var descriptor = coarseRectangle(request.worldSeed(), IslandDomainFingerprint.from(preset), 95, 128);
		var plan = assertInstanceOf(LandmassPreparation.Plan.class, prep.plan(descriptor, new LandmassPreparation.Named(quality)));
		var work = Workload.fromPlan(plan);
		assertEquals(256, work.landSpacingBlocks());
		assertEquals(12_160, work.coarseLandPoints().orElseThrow());
		assertTrue(work.frameColumns() <= NativeAdaptiveDrainage.LINEAR_PIN_LIMIT);

		var climate = RunoffProfile.CLIMATE_REDISTRIBUTED_V1;
		var counts = FullModePreparationEstimate.schedule(work, 30, climate, 16, quality);
		var planned = FullModePreparationEstimate.schedule(plan, 30, climate, 16, quality);
		// 96 x 129 occupied pages. The first 128 rows fill all 12,288 slots.
		// The last row has 95 land corners, each touching two uncovered quadrants.
		double millionColumns = 95 * 2 * 128 * 128 / 1_000_000.0;
		assertEquals(millionColumns * 0.662, planned.setup() - counts.setup(), 1e-9);
		assertEquals(millionColumns * 0.328 * 30, planned.evolution() - counts.evolution(), 1e-9);
		assertEquals(counts.publication(), planned.publication());
		assertEquals(FullModePreparationEstimate.schedule(work, 30, climate, 16, quality, descriptor.coarseLandMask()), planned);
	}

	private static HydrologyDomainDescriptor coarseRectangle(long seed, IslandDomainFingerprint fingerprint, int width, int depth) {
		int version = CanonicalLandmassResolver.ALGORITHM_VERSION;
		int spacing = CanonicalLandmassResolver.COARSE_SPACING;
		int refinement = CanonicalLandmassResolver.CONNECTION_SPACING;
		int guard = CanonicalLandmassResolver.OCEAN_GUARD_CELLS;
		var mask = new long[width * depth];
		for (int x = 0; x < width; x++) for (int z = 0; z < depth; z++) {
			mask[x * depth + z] = HydrologyDomainDescriptor.pack(x, z);
		}
		var land = new HydrologyBounds(0, 0, (width - 1) * spacing, (depth - 1) * spacing).expand(spacing);
		var sampling = land.expand(guard * spacing);
		var empty = new long[0];
		var id = HydrologyDomainId.create(seed, fingerprint, 0, 0, version);
		long hash = HydrologyDomainIntegrity.hash(seed, fingerprint.value(), version, 0, 0, land, sampling,
			spacing, refinement, guard, mask, empty, empty);
		return new HydrologyDomainDescriptor(id, seed, fingerprint, version, 0, 0, land, sampling,
			spacing, refinement, guard, mask, empty, empty, hash);
	}

	@Test
	void upperScenarioCoversColdCostsAndTheMeasuredOwnerPublication() {
		var climate = RunoffProfile.CLIMATE_REDISTRIBUTED_V1;
		var resolved = new Workload(REFERENCE, OptionalLong.of(11_039), 256, OptionalLong.empty());
		assertTrue(FullModePreparationEstimate.estimate(resolved, 30, climate).wallSeconds().high() >= 2_873.079);
		var owner = new Workload(new PreparationLattice(-2304, -5376, 12, 3265, 2897, true),
			OptionalLong.of(11_039), 256, OptionalLong.empty());
		var range = FullModePreparationEstimate.estimate(owner, 30, climate).wallSeconds();
		assertTrue(range.high() >= 2_146.615);
		// At the reference frame the exact-work branch has no transfer margin. Include
		// the entire slow case and the 27 s + 1.1 s/epoch cold allowance in the transfer.
		var measured = new Workload(owner.lattice(), owner.coarseLandPoints(), 256, OptionalLong.of(232_879_445));
		var exact = FullModePreparationEstimate.estimate(measured, 30, climate).wallSeconds();
		assertEquals((exact.high() + 60) * 1.32, range.high(), 1e-5);
		var tiny = new Workload(new PreparationLattice(0, 0, 8, 241, 145, true),
			OptionalLong.of(26), 256, OptionalLong.empty());
		var small = FullModePreparationEstimate.estimate(tiny, 30, climate).wallSeconds();
		assertTrue(small.upperError() >= 60);
		assertTrue(small.high() < range.high());
	}

	@Test
	void dispatchHonoursTheDeadlineBetweenWholeIslands() {
		var work = new Workload(REFERENCE, OptionalLong.of(100), 64, OptionalLong.empty());
		var basis = SurfaceBasis.COARSE_LAND_AREA;
		var runoff = RunoffProfile.CLIMATE_REDISTRIBUTED_V1;
		var first = new Estimate(work, 30, runoff, basis, 1, new WallSeconds(4, 5, 9));
		var next = new Estimate(work, 30, runoff, basis, 1, new WallSeconds(6, 7, 8));
		var plans = List.of(first, next, next);
		var quality = FluvialQuality.BALANCED;
		assertEquals(new WallSeconds(16, 19, 25), FullModePreparationEstimate.dispatch(plans, 16, quality, 0).totalWallSeconds());
		for (int seconds : new int[] {1, 5}) {
			var result = FullModePreparationEstimate.dispatch(plans, 16, quality, seconds);
			assertEquals(List.of(first), result.islands());
			assertEquals(first.wallSeconds(), result.totalWallSeconds());
		}
		var limited = FullModePreparationEstimate.dispatch(plans, 16, quality, 6);
		assertEquals(2, limited.islands().size());
		assertEquals(next, limited.islands().getLast());
		assertEquals(new WallSeconds(10, 12, 14), limited.totalWallSeconds());
		assertEquals(plans, FullModePreparationEstimate.dispatch(plans, 16, quality, Integer.MAX_VALUE).islands());
	}

	@Test
	void scalesClimateByWorkerCapacityAndQualityWithoutScalingSuppliedProofCounts() {
		var lattice = new PreparationLattice(-2304, -5376, 12, 3265, 2897, true);
		var work = new Workload(lattice, OptionalLong.of(11_039), 256, OptionalLong.empty());
		var climate = RunoffProfile.CLIMATE_REDISTRIBUTED_V1;
		var balanced = FluvialQuality.BALANCED;
		var reference = FullModePreparationEstimate.estimate(work, 30, climate);
		assertEquals(reference, FullModePreparationEstimate.estimate(work, 30, climate, 16, balanced));
		double previous = reference.wallSeconds().central();
		for (int workers : new int[] {8, 6, 4, 2, 1}) {
			var scaled = FullModePreparationEstimate.estimate(work, 30, climate, workers, balanced);
			assertTrue(scaled.wallSeconds().central() > previous);
			assertEquals(reference.modeledEvaluationsPerEpoch(), scaled.modeledEvaluationsPerEpoch());
			previous = scaled.wallSeconds().central();
		}
		var four = FullModePreparationEstimate.estimate(work, 30, climate, 4, balanced).wallSeconds();
		var two = FullModePreparationEstimate.estimate(work, 30, climate, 2, balanced).wallSeconds();
		assertTrue(two.upperError() / two.central() > four.upperError() / four.central());
		var detailed = FullModePreparationEstimate.estimate(work, 30, climate, 16, FluvialQuality.DETAILED);
		assertTrue(detailed.wallSeconds().central() > reference.wallSeconds().central());
		var draft = new Workload(new PreparationLattice(-2304, -5376, 24, 1633, 1449, true),
			work.coarseLandPoints(), 256, OptionalLong.empty());
		var fast = new Workload(new PreparationLattice(-2304, -5376, 16, 2449, 2173, true),
			work.coarseLandPoints(), 256, OptionalLong.empty());
		var coarse = FullModePreparationEstimate.estimate(draft, 30, climate, 16, FluvialQuality.DRAFT);
		var middle = FullModePreparationEstimate.estimate(fast, 30, climate, 16, FluvialQuality.FAST);
		assertTrue(coarse.wallSeconds().central() < middle.wallSeconds().central());
		assertTrue(middle.wallSeconds().central() < reference.wallSeconds().central());
		assertEquals(reference.modeledEvaluationsPerEpoch(), coarse.modeledEvaluationsPerEpoch());
		var exact = new Workload(lattice, work.coarseLandPoints(), 256, OptionalLong.of(1234));
		for (var quality : FluvialQuality.values()) {
			assertEquals(1234.0, FullModePreparationEstimate.estimate(exact, 30, climate, 16, quality).modeledEvaluationsPerEpoch());
		}
	}

	@Test
	void scalesGenerationCpuByLandAndEffectiveParallelismAndOtherWorkBySolveNodes() {
		var model = new Publication(289, 128, 25, 120, 0.5, 4.0, 10.0);
		var grid = new PreparationLattice(0, 0, 4, 5, 5, true);
		var dense = new PreparationLattice(0, 0, 2, 9, 9, true);
		assertEquals(25.0, model.wallSeconds(new Workload(grid, OptionalLong.empty(), 8, OptionalLong.empty())));
		assertEquals(34.0, model.wallSeconds(new Workload(grid, OptionalLong.empty(), 8, OptionalLong.empty()), 4));
		assertEquals(25.0, model.wallSeconds(new Workload(grid, OptionalLong.of(2), 8, OptionalLong.empty())));
		assertEquals(17.5, model.wallSeconds(new Workload(grid, OptionalLong.of(1), 8, OptionalLong.empty())));
		assertEquals(10.0, model.wallSeconds(new Workload(grid, OptionalLong.of(0), 8, OptionalLong.empty())));
		assertEquals(15.0 * 289 / 128 + 10.0,
			model.wallSeconds(new Workload(grid, OptionalLong.of(Long.MAX_VALUE), 8, OptionalLong.empty())));
		assertEquals(15.0 + 10.0 * 81 / 25,
			model.wallSeconds(new Workload(dense, OptionalLong.of(2), 8, OptionalLong.empty())));
	}

	@Test
	void bothProfilesChargePublicationOnceEvenWithAnExactEpochCount() {
		var half = new Workload(REFERENCE, OptionalLong.of(2_048), 256, OptionalLong.of(0));
		var full = new Workload(REFERENCE, OptionalLong.of(4_096), 256, OptionalLong.of(0));
		var climate = RunoffProfile.CLIMATE_REDISTRIBUTED_V1;
		double publicationDelta = FullModePreparationEstimate.estimate(full, 1, climate).wallSeconds().central()
			- FullModePreparationEstimate.estimate(half, 1, climate).wallSeconds().central();
		assertTrue(publicationDelta > 0);
		for (var runoff : new RunoffProfile[] { climate, RunoffProfile.LEGACY }) {
			var a = FullModePreparationEstimate.estimate(half, 30, runoff).wallSeconds();
			var b = FullModePreparationEstimate.estimate(full, 30, runoff).wallSeconds();
			assertEquals(publicationDelta, b.low() - a.low(), 1e-8);
			assertEquals(publicationDelta, b.central() - a.central(), 1e-8);
			assertEquals(publicationDelta, b.high() - a.high(), 1e-8);
		}
	}

	@Test
	void separatesEpochWorkFromFixedCostAndRetainsGraphCostWhenProofsAreFree() {
		var unknown = new Workload(REFERENCE, OptionalLong.empty(), 12, OptionalLong.empty());
		var noProofs = new Workload(REFERENCE, OptionalLong.empty(), 12, OptionalLong.of(0));
		var once = FullModePreparationEstimate.estimate(unknown, 15, RunoffProfile.CLIMATE_REDISTRIBUTED_V1);
		var twice = FullModePreparationEstimate.estimate(unknown, 30, RunoffProfile.CLIMATE_REDISTRIBUTED_V1);
		var free = FullModePreparationEstimate.estimate(noProofs, 30, RunoffProfile.CLIMATE_REDISTRIBUTED_V1);
		var earlyFree = FullModePreparationEstimate.estimate(noProofs, 15, RunoffProfile.CLIMATE_REDISTRIBUTED_V1);
		assertEquals(SurfaceBasis.SUPPLIED_EVALUATIONS, free.surfaceBasis());
		assertEquals(0.0, free.modeledEvaluationsPerEpoch());
		var time = twice.wallSeconds();
		assertTrue(time.central() > once.wallSeconds().central());
		assertTrue(time.central() < 2 * once.wallSeconds().central());
		assertTrue(free.wallSeconds().central() < time.central());
		assertTrue(free.wallSeconds().central() > earlyFree.wallSeconds().central());
		assertTrue(time.lowerError() > 0 && time.upperError() > 0);
		assertEquals(time.central() - time.low(), time.lowerError());
		assertEquals(time.high() - time.central(), time.upperError());
	}

	@Test
	void convertsIdentityGridAreaAndFallsBackToTheInclusiveFrame() {
		var coarse = new Workload(REFERENCE, OptionalLong.of(100), 64, OptionalLong.empty());
		var fine = new Workload(REFERENCE, OptionalLong.of(1600), 16, OptionalLong.empty());
		var unknown = new Workload(REFERENCE, OptionalLong.empty(), 1, OptionalLong.empty());
		var a = FullModePreparationEstimate.estimate(coarse, 30, RunoffProfile.LEGACY);
		var b = FullModePreparationEstimate.estimate(fine, 30, RunoffProfile.LEGACY);
		var c = FullModePreparationEstimate.estimate(unknown, 30, RunoffProfile.LEGACY);
		assertEquals(1_382_179_585.0, coarse.frameColumns());
		assertEquals(SurfaceBasis.COARSE_LAND_AREA, a.surfaceBasis());
		assertEquals(SurfaceBasis.REFERENCE_LAND_FRACTION, c.surfaceBasis());
		assertEquals(a.modeledEvaluationsPerEpoch(), b.modeledEvaluationsPerEpoch());
		assertEquals(a.wallSeconds(), b.wallSeconds());
		assertTrue(a.modeledEvaluationsPerEpoch() > 0 && a.modeledEvaluationsPerEpoch() < c.modeledEvaluationsPerEpoch());
		assertTrue(a.wallSeconds().central() < c.wallSeconds().central());
		assertThrows(IllegalArgumentException.class, () -> new Workload(REFERENCE, OptionalLong.of(-1), 16, OptionalLong.empty()));
	}

	@Test
	void editorPreflightUsesActualDispatchWithoutStartingTheSolver(@TempDir Path directory) throws Exception {
		FluvialTransportTestBootstrap.bootstrap();
		var preset = FluvialPreparationServiceTest.canonicalRequest(FluvialQuality.DRAFT, false).preset();
		preset.world().properties.spawnType = SpawnType.WORLD_ORIGIN;
		preset.world().continent.continentType = ContinentType.MULTI;
		preset.world().continent.continentScale = 600;
		preset.fluvialErosion().maximumComputedIslands = 2;
		preset.fluvialErosion().fastMode = false;
		preset.fluvialErosion().worldPolicy = FluvialWorldPolicy.FOLLOWS_EXPLORATION;
		var noises = TestContexts.noise(preset);
		var closed = new AtomicInteger();
		var service = CanonicalWorldFixture.service(FluvialPreparationServiceTest.store(directory), 1, () -> 2L << 30,
			(x, z) -> Math.abs(z) <= 96 && (Math.abs(x) <= 128 || Math.abs(x - 512) <= 96), closed);
		service.computeForTest((plan, ordinal) -> fail("preflight dispatched a computation"));
		long seed = 0x7a11_0000_0000_002aL;
		var request = FluvialPreparationRequest.forEditor(preset, noises, seed);
		assertThrows(CancellationException.class, () -> service.estimateFullMode(request, () -> true));
		assertEquals(0, closed.get());
		var spawn = service.estimateFullMode(request, () -> false).orElseThrow();
		assertEquals(1, spawn.islands().size());
		var primary = spawn.islands().getFirst();
		assertEquals(SurfaceBasis.COARSE_LAND_AREA, primary.surfaceBasis());
		assertTrue(primary.workload().coarseLandPoints().orElseThrow() > 0);
		assertEquals(preset.fluvialErosion().landscapeAge, primary.epochs());
		assertEquals(request.effectiveSettings().effective().runoffProfile(), primary.runoff());
		assertEquals(primary.wallSeconds(), spawn.totalWallSeconds());
		assertEquals(FullModePreparationEstimate.estimate(primary.workload(), primary.epochs(), primary.runoff(),
			1, FluvialQuality.DRAFT), primary);
		preset.fluvialErosion().worldPolicy = FluvialWorldPolicy.PRECOMPUTED_SET_ONLY;
		var eager = service.estimateFullMode(FluvialPreparationRequest.forEditor(preset, noises, seed), () -> false).orElseThrow();
		assertEquals(2, eager.islands().size());
		assertEquals(primary, eager.islands().getFirst());
		assertTrue(eager.totalWallSeconds().central() > spawn.totalWallSeconds().central());
		var limited = FluvialPreparationRequest.forEditor(preset, noises, seed, new FluvialPreparationOptions(1));
		var budgeted = service.estimateFullMode(limited, () -> false).orElseThrow();
		assertEquals(spawn, budgeted);
		assertTrue(closed.get() >= 2);
		int beforeFast = closed.get();
		preset.fluvialErosion().fastMode = true;
		assertTrue(service.estimateFullMode(FluvialPreparationRequest.forEditor(preset, noises, seed), () -> false).isEmpty());
		assertEquals(beforeFast, closed.get());
	}
}
