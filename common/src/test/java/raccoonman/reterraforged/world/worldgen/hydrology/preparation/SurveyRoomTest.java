package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.ErosionForcing;
import raccoonman.reterraforged.world.worldgen.hydrology.ErosionOverrides;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRequest.Origin;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionSolver;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HeapRegions;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.NetworkWorkspace;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolverColumns;

/** What a landmass reserves for the survey of its blocks and behind it, and what of that it is taken to hold already. */
class SurveyRoomTest {
	private static final String ENGINE = "rtf.fluvial.evolutionEngine";
	private static final long MIB = 1L << 20, MAX = 8L << 30, RESERVE = Origin.OTHER.headroom(MAX), ALLOWANCE = 32L * MIB;
	/** Reserved and live bytes of what the graph is built from, the same of the graph, and the columns of the solver's state. */
	private static final long PROVIDER = 300L * MIB, CONTROLS = 10L * MIB, GRAPH = 400L * MIB, ROUTES = 390L * MIB, STATE = 250L * MIB;
	private static final PreparationLattice LATTICE = GraphAdmissionFixture.materialFrame(false);

	private PlayHeap heap = new PlayHeap(MAX);

	/** Everything there is to reserve fits, and a byte less than what is still to come does not. */
	private void takes(Runnable step, long reservedBytes, long heldBytes) {
		long before = this.heap.account.reserved();
		this.heap.freeBytes.set(RESERVE + ALLOWANCE + reservedBytes - heldBytes - 1L);
		assertThrows(LandmassPreparation.HeapRefusal.class, step::run);
		assertEquals(before, this.heap.account.reserved(), "a refused step changes nothing");
		this.heap.freeBytes.incrementAndGet();
		step.run();
		assertEquals(reservedBytes, this.heap.account.reserved());
	}

	/** A solve whose graph is built and whose erosion has this many steps. */
	private final class Eroding implements AutoCloseable {
		final LandmassPreparation.Plan plan;
		final LandmassPreparation.HeapAllowance solve;
		final EpochWorkspace epochs = new EpochWorkspace(null, LATTICE.nodes(), budget -> {}, () -> {}, bytes -> {});

		Eroding(int steps) {
			TestContexts.bootstrapMinecraft();
			var preset = TestContexts.preset();
			preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
			var preparation = new LandmassPreparation(preset, TestContexts.noise(preset), 42L, SurveyRoomTest.this.heap.freeBytes::get,
				() -> { throw new AssertionError("unexpected sampling"); }, ErosionForcing.PRODUCTION, ErosionOverrides.PRODUCTION, true, Origin.OTHER,
				FluvialPreparationRequest.freezeStrata(preset, 42L), SurveyRoomTest.this.heap.collector);
			this.plan = (LandmassPreparation.Plan) preparation.plan(LandmassPreparationTest.descriptor(preset), new LandmassPreparation.Budget(500_000));
			var owner = new LandmassOwnership(this.plan.descriptor(), (x, z, sample) -> { throw new AssertionError("unexpected read"); }, () -> false);
			var graph = new AdaptiveDrainage.GraphSize(new AdaptiveDrainage.Bounds(0, 0, 24_577, 24_577), 4_194_304L, 4_300_000, 4_194_304, 4_194_304,
				33_529_860, 32_768, 0L, GRAPH, 2, 4_194_302, 2, 16_764_928, 280_000, 33_529_858, 300_000, 2, 0, 0, 0, 51_000, ROUTES, 0L);
			var bound = FullModeWorkspace.bound(graph, LATTICE, PROVIDER, CONTROLS, new NativeAdaptivePlacementBase.Layout(1, 1, 2), MIB, false, false);
			this.solve = preparation.new HeapAllowance(this.plan, SurveyRoomTest.this.heap.account);
			this.solve.sampled(LATTICE, owner);
			this.solve.erosion(ErosionParameters.builder().set("steps", Integer.toString(steps)).build(), 1);
			this.solve.epochs = this.epochs;
			this.solve.prepareIsland(bound, new BlockCompositionAssembly.OutputDomain(graph.leaves(), 0, graph.owned(), LATTICE.nodes(), 256), decision -> {});
		}

		@Override public void close() { this.solve.close(); }
	}

	/** Four bytes a node of this lattice fill a region of 32 MiB and end in a second one. */
	@ParameterizedTest @ValueSource(ints = {0, 32})
	void behindTheLastEpochOnlyTheStateAndTheInputAreTakenToBeThere(int regionMiB) throws FluvialPreparationRefusedException {
		this.heap = new PlayHeap(MAX, regionMiB * MIB);
		var regions = this.heap.account.regions();
		long nodes = LATTICE.nodes(), game = 2L << 30;
		try (var island = new Eroding(1)) {
			island.solve.reserveProposal(new ErosionSolver.ProposalBudget(100L * MIB, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L));
			island.solve.releaseProposal();
			island.solve.networkWindow(NetworkWorkspace.bound(LATTICE.width(), LATTICE.height(), 0, 1000, HeapRegions.NONE));
			island.solve.graphAdmission(LATTICE, () -> false).admit(PROVIDER + GRAPH, CONTROLS + ROUTES, 100L * MIB, AdaptiveDrainage.Allocation.RESUME, 0L,
				Long.MAX_VALUE);
			// The graph and the columns of the network have gone when the game collects.
			this.heap.freeBytes.set(MIB);
			long columns = (SolverColumns.INPUT + SolverColumns.PUBLISHED) * nodes;
			assertEquals(regionMiB == 0 ? 0L : 6L * 29_335_528L, SolverColumns.input(nodes, regions) + SolverColumns.published(nodes, regions) - columns);
			this.heap.marked(game + SolverColumns.input(nodes, regions) + SolverColumns.published(nodes, regions));
			long room = MAX - RESERVE - game - this.heap.account.reserved();
			assertTrue(this.heap.account.fits(new MemoryNeed(room, true, true)));
			assertFalse(this.heap.account.fits(new MemoryNeed(room + 1L, true, true)), "the game would pay for what the solve no longer holds");
		}
	}

	@ParameterizedTest @CsvSource({"regular, 0", "regular, 32", "native, 0"})
	@ResourceLock(Resources.SYSTEM_PROPERTIES)
	void theGraphLeavesBeforeTheSurveyAndTheRillsComeBehindIt(String engine, int regionMiB) {
		this.heap = new PlayHeap(MAX, regionMiB * MIB);
		String previous = System.setProperty(ENGINE, engine);
		try (var island = new Eroding(30)) {
			var solve = island.solve;
			var plan = island.plan;
			int nodes = LATTICE.nodes();
			var regions = this.heap.account.regions();
			long input = SolverColumns.input(nodes, regions), published = SolverColumns.published(nodes, regions);
			long rills = plan.rillWorkspace(nodes) + 2L * regions.end(4L * nodes);
			assertTrue(rills > 64L * MIB);
			// A second attempt of the native engine goes on with the graph of the first. The regular one builds another.
			boolean stays = engine.equals("native");
			long survey = PROVIDER + (stays ? GRAPH : 0L) + input + published + STATE, held = CONTROLS + (stays ? ROUTES : 0L) + input;
			takes(() -> solve.handoff(STATE, () -> false), survey, held + published + STATE);
			takes(() -> solve.handoff(0L, () -> false), survey + rills, held + published + STATE);
			takes(solve::discardAttempt, plan.coarseBytes(nodes) + plan.heldRills(nodes) + PROVIDER + GRAPH, held);
		} finally {
			if (previous == null) System.clearProperty(ENGINE);
			else System.setProperty(ENGINE, previous);
		}
	}
}
