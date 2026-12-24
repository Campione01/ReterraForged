package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveMemoryProjection;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HeapRegions;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.PublicationColumns;

import static org.junit.jupiter.api.Assertions.*;

class FullModeWorkspaceTest {
	@Test
	void validationDoesNotBorrowRillsOrStopAtTheCoarseBalance() {
		long budget = 365L * 625;
		for (long delta : new long[]{-1, 0, 1}) {
			var window = FullModeWorkspace.Coarse.of(budget, 75, budget - 75 + delta, true);
			assertEquals(Math.max(0, delta), window.extra());
			assertEquals(Math.max(0, -delta), window.deferred());
			assertEquals(budget - 75 + delta, window.liveLimit());
		}
		var excess = FullModeWorkspace.Coarse.of(budget, budget + 1, 542413, true);
		assertEquals(542414, excess.extra());
		assertEquals(0, excess.deferred());
		assertEquals(314288, FullModeWorkspace.Coarse.of(budget, 0, 542413, false).extra());
		assertEquals(0, FullModeWorkspace.Coarse.of(budget, 1, 10, false).deferred());
		var stages = new FullModeWorkspace.Bound(10, 0, 60, 40, 50, 10, 0, null, excess.extra());
		assertEquals(542454, stages.increment());
	}

	@Test
	void bindingAndItsFirstHandbackShareOneCollectionWindow() throws Exception {
		long mib = 1L << 20;
		for (boolean wide : new boolean[]{false, true}) {
			try (var fixture = new GraphAdmissionFixture(512 * mib, FluvialPreparationRequest.Origin.EDITOR)) {
				fixture.free.set(858_993_460L + 100 * mib);
				fixture.afterCollection = fixture.free.get();
				long before = fixture.collector.collections();
				var graph = new FullModeWorkspace.Bound(68 * mib, 8 * mib, 64 * mib, 3, 4, 0, 0, null);
				assertEquals(FluvialPreparationProgress.MemoryDecision.ON_DEMAND, fixture.bind(graph, wide));
				assertEquals(wide ? 0 : 1, fixture.collector.collections() - before);
				assertEquals(68 * mib, fixture.reservations.reserved());
			}
		}
	}

	@Test
	void aGraphDecisionUsesOnlyTheCurrentLeaseAndRefusesJustBelowItsLowerBound() throws Exception {
		long mib = 1L << 20;
		var phases = new FullModeWorkspace.Bound(68 * mib, 0, 64 * mib, 3, 4, 0, 0, null);
		try (var fixture = new GraphAdmissionFixture(512 * mib, FluvialPreparationRequest.Origin.EDITOR)) {
			long limit = 858_993_460L;
			fixture.free.set(limit + 100 * mib - 1);
			fixture.afterCollection = fixture.free.get();
			var denied = assertThrows(LandmassPreparation.HeapRefusal.class, () -> fixture.bind(phases));
			var detail = FluvialPreparationRefusedException.canonical(denied.outcome(), FluvialQuality.BALANCED, 0, 0);
			assertNotNull(detail.forecast());
			assertTrue(detail.forecast().lowerBound());
			fixture.free.incrementAndGet();
			fixture.afterCollection = fixture.free.get();
			assertEquals(FluvialPreparationProgress.MemoryDecision.ON_DEMAND, fixture.bind(phases));
			assertEquals(68 * mib, fixture.reservations.reserved());
			fixture.free.set(limit + 164 * mib);
			assertEquals(FluvialPreparationProgress.MemoryDecision.GUARANTEED, fixture.bind(phases));
			assertEquals(164 * mib, fixture.reservations.reserved());
			assertEquals(64 * mib, fixture.publication().surveyLimit());
		}
	}

	@Test
	void bindingUsesTheHeldGraphEvenWhenTheBackingDiffersFromTheStartEstimate() {
		var lattice = new PreparationLattice(0, 0, 8, 257, 257, true);
		var layout = new NativeAdaptivePlacementBase.Layout(1, 1, 2);
		for (int backed : new int[] {0, 500, 1023}) {
			long resident = 430_000_000L - 393_312L * backed;
			var graph = new raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.GraphSize(
				new raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds(0, 0, 2049, 2049),
				4_194_304L, 4_300_000, 4_194_304, 4_194_304, 33_529_860, 32768, backed, resident,
				2, 4_194_302, 2, 16_764_928, 280_000, 33_529_858, 300_000, 2, 0, 0, 0,
				51_000, resident - 4096, 0);
			var value = FullModeWorkspace.bound(graph, lattice, 4321, 0, layout, 1L << 20, false, false);
			assertEquals(resident + 4321, value.first());
			assertEquals(value.flow().working(), value.working());
			// The two ends of the frame are in tile -1 and 64 after shore expansion.
			// The coast keeps the masks of 64 tiles, here of 32 blocks, for the courses of the rivers.
			long light = HybridPublication.workspaceBytes(Math.ceilDiv(66 * 66, 64)) + 21_376;
			long body = Integer.MAX_VALUE - 44L * graph.leaves() - 60;
			long consumed = PublicationColumns.storageBound(graph.owned());
			long merge = PublicationColumns.mergeBound(graph.owned(), body);
			assertEquals(NativePublicationSurvey.boundedBytes(layout, 1L << 20, true) + light + consumed + merge,
				value.survey());
			assertEquals(value.index() + value.survey(), value.publication());
			assertTrue(value.increment() >= value.publication());
		}
	}

	@Test
	void theFirstLaneAndReplayOverlapTheFinalGraphButExtraWorkersAreOptional() {
		var layout = new NativeAdaptivePlacementBase.Layout(3, 2, 2);
		long tile = 192L * 192 * (192 + 512) + (1L << 20);
		long bytes = NativePublicationSurvey.requiredBytes(layout, tile, 2, 2048, 25088, BlockCompositionAssembly.dryBufferBytes(), false);
		long one = 768L + 12 * 256 + 64;
		assertEquals(2 * one + 8192 + 25088 + 8208 + 768 + 3073 * one + 4 * (5120 + 16384)
			+ tile + 4096 + (1L << 20) - 1, bytes);
	}

	@Test
	@org.junit.jupiter.api.parallel.ResourceLock(org.junit.jupiter.api.parallel.Resources.SYSTEM_PROPERTIES)
	void frozenFrameAccountsForGrowthAndChecksEachPhaseAgainstTheColdLease() {
		TestContexts.bootstrapMinecraft();
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		var preparation = new LandmassPreparation(preset, TestContexts.noise(preset), 42L, true);
		var descriptor = LandmassPreparationTest.descriptor(preset);
		var plan = assertInstanceOf(LandmassPreparation.Plan.class,
			preparation.plan(descriptor, new LandmassPreparation.Named(FluvialQuality.BALANCED)));
		var layout = new NativeAdaptivePlacementBase.Layout(3, 2, 2);
		var placement = new FullModeMemoryForecast.Placement(layout, 192L * 192 * 704 + (1L << 20), 32L << 20, true);
		var input = preparation.memoryInput(plan, 16, placement, HeapRegions.NONE);
		var frame = new PreparationLattice(-2496, -5376, 12, 3297, 2913, true);
		var grown = LatticeGrowth.canonical(frame, plan.rule().nodeBudget(), true).maximumFrame();
		assertEquals(3383, grown.width());
		assertEquals(2999, grown.height());
		// Only the native engine has this projection.
		String engine = System.setProperty("rtf.fluvial.evolutionEngine", "native");
		try {
			checkNativePhases(plan, input, frame, grown);
		} finally {
			if (engine == null) System.clearProperty("rtf.fluvial.evolutionEngine");
			else System.setProperty("rtf.fluvial.evolutionEngine", engine);
		}
	}

	private static void checkNativePhases(LandmassPreparation.Plan plan, FullModeMemoryForecast.Input input, PreparationLattice frame,
			PreparationLattice grown) {
		long columns = (1L + grown.maxX() - grown.originX()) * (1L + grown.maxZ() - grown.originZ());
		var limits = plan.nativeLimits(grown, columns, plan.rule().nodeBudget());
		var demand = FullModeWorkspace.occupancy(input, grown, limits, 11039);
		long fixed = plan.growthHeapBytes(frame, grown);
		var stages = FullModeWorkspace.project(input, grown, limits, demand, fixed);
		long peak = stages.peak().bytes();
		assertEquals((384L + 32L) << 20, FullModeWorkspace.VALLEY_PACK_BYTES);
		assertEquals(stages.validation() + FullModeWorkspace.valleyEstimate(grown.spacing()), stages.packing());
		assertTrue(peak >= stages.packing());
		assertEquals(stages.proposal() + stages.mandatorySurvey(), stages.publication());
		String property = "rtf.fluvial.publication";
		String previous = System.setProperty(property, "native");
		try {
			var ordinary = FullModeWorkspace.project(input, grown, limits, demand, fixed);
			long exact = Math.min(limits.columnLimit(), Math.ceilDiv(2L * demand.active(), 3));
			long added = Math.min(exact, limits.columnLimit() - exact);
			int words = HybridPublication.ShoreGrid.enclosing(NativeAdaptiveDrainage.frame(grown, limits), 8, 128).words();
			long extra = HybridPublication.workspaceBytes(words) + 283_648 + PublicationColumns.storageBound(exact)
				+ PublicationColumns.mergeBound(exact + added, 71 * exact + 47 * added);
			long pages = 3073 + Math.min(exact, Math.ceilDiv(demand.active(), 1024L));
			assertEquals(extra + pages * BlockCompositionAssembly.Lease.array(8L * 256),
				stages.publication() - ordinary.publication());
		} finally {
			if (previous == null) System.clearProperty(property);
			else System.setProperty(property, previous);
		}
		assertTrue(stages.validationIncrement() > 24L * grown.nodes());
		assertTrue(stages.validation() > stages.proposal());
		assertTrue(peak >= stages.sampling() && peak >= stages.hierarchy() && peak >= stages.flow());
		assertTrue(peak >= stages.validation() && peak >= stages.publication());
		assertTrue(peak >= 5_379_338_665L, stages::toString);
		System.out.println("Projected phases " + stages);
	}

	@Test
	void terminalDischargeAndPartialReplayPagesRemainCharged() {
		var bounds = new raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds(0, 0, 128, 128);
		var profile = new raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Profile(256, 64, 8);
		var demand = new AdaptiveMemoryProjection.Occupancy(2049, 2048, 1700, 5800, 150, 6, 4500, 20, 1, 257, 1025);
		var ordinary = new AdaptiveMemoryProjection.Occupancy(2049, 2048, 1700, 5800, 150, 6, 4500, 20, 0, 256, 1024);
		var a = AdaptiveMemoryProjection.project(bounds, profile, 2048, 4096, 65, demand, 0, 0);
		var b = AdaptiveMemoryProjection.project(bounds, profile, 2048, 4096, 65, ordinary, 0, 0);
		assertEquals(2048 * 8 + 32, a.graph() - b.graph());
		assertEquals(a.corridor(), b.corridor(), "route updates and repeated cell crossings do not grow a source index");
		assertEquals(20992, a.replay() - b.replay());
	}
}
