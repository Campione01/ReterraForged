package raccoonman.reterraforged.world.worldgen.hydrology.preparation.fast;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CancellationException;

import com.sun.management.ThreadMXBean;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelNetwork;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionSolver;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionState;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HeapRegions;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Lattice;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.PublicSettings;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.QuickSolveMemoryTest;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverPieces;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

@org.junit.jupiter.api.extension.ExtendWith(raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverLine.class)
class StackWorkspaceTest {
	private static final int SIDE = 73;
	private static final int N = SIDE * SIDE;
	// Three input float columns, two input masks, three boundary masks,
	// packed rock, four state words and flags, two empty lake arrays, three
	// lattice direction tables, the routing columns and chunk directory.
	private static final long COLUMNS = 7L * 21_360 + 7L * 5_376 + 64 + 256 + 73_600;
	private static final long DIRECTORY = 21_088;
	private static final long PAGES = DIRECTORY + 2_048L * 1_072;
	// Three empty lists of the lakes, the ground before the pass, three int
	// columns, the marks and the three lists of knobs.
	private static final long PLANING = 112 + 4L * 21_360 + 5_376 + 3L * 4_128;

	private static class Owner implements SolveControl, FastRealistic.StackOwner {
		final RuntimeException refusal = new RuntimeException("FAST coarse limit");
		final List<Long> requests = new ArrayList<>();
		long limit = Long.MAX_VALUE;
		long current;
		boolean cancelAfterDirectory;

		@Override public void fastStackBytes(long bytes) {
			this.requests.add(bytes);
			if (bytes > this.limit) throw this.refusal;
			this.current = bytes;
		}
		@Override public boolean cancelled() { return this.cancelAfterDirectory && this.current > 0; }
		@Override public void progress(String stage, double fraction) {
			if (stage.equals("network")) assertEquals(0, this.current);
		}
	}

	private static final class OwnerInRegions extends Owner implements ErosionSolver.MaterialLease {
		private final HeapRegions regions;

		OwnerInRegions(HeapRegions regions) { this.regions = regions; }
		@Override public HeapRegions regions() { return this.regions; }
	}

	private static HydrologyInput dense(SolveControl control) {
		float[] base = new float[N], rock = new float[N], rain = new float[N];
		byte[] kind = new byte[N], owned = new byte[N];
		Arrays.fill(rock, 1);
		Arrays.fill(rain, 1);
		// Every land cell drains east to its own ocean outlet.
		for (int z = 12; z <= 60; z++) {
			for (int x = 12; x <= 60; x++) {
				if (((x + z) & 1) != 0) continue;
				int i = z * SIDE + x;
				base[i] = 20;
				kind[i] = HydrologyInput.LAND;
				owned[i] = 1;
			}
		}
		var erosion = ErosionParameters.builder().set("steps", "1").set("threads", "2").set("strength", "0")
			.set("dither", "0").set("seaLevel", "0").set("sediment", "false").set("breachMaxDepth", "0").build();
		return new HydrologyInput(0, 0, 8, SIDE, SIDE, 0, base, kind, owned, rock, rain, erosion,
			new ChannelNetwork.Parameters(), new ReadParameters(), control, null, HydrologyInput.BoundaryMode.OWNED_DIVIDE);
	}

	@Test
	void paysTheLiveColumnsAndBothStackPagesPerChunkBeforeAllocation() {
		var owner = new Owner();
		owner.limit = COLUMNS + PAGES;
		var metered = FastPreparation.solveDetailed(dense(owner));
		var ordinary = FastPreparation.solveDetailed(dense(SolveControl.NONE));
		assertEquals(1_201, metered.routing().outletCount);
		assertEquals(1_024, metered.routing().chunkCount);
		assertEquals(1_784_895, PAGES - 81L * N);
		assertEquals(2_045_967, owner.limit - (long) FastPreparation.BYTES_PER_NODE * N);
		assertEquals(List.of(COLUMNS + DIRECTORY, COLUMNS + PAGES, 0L, COLUMNS + PLANING), owner.requests.subList(0, 4));
		// Planing releases its rings before the writer holds the packed columns and ocean mask.
		int asked = owner.requests.size();
		assertEquals(List.of(COLUMNS + PLANING, 0L, 354_274L, 0L), owner.requests.subList(asked - 4, asked));
		assertEquals(0, metered.routing().retainedStackScratchBytes());
		assertEquals(PAGES, ordinary.routing().retainedStackScratchBytes());
		assertEquals(ordinary.result().contentHash, metered.result().contentHash);
		assertEquals(ordinary.routing().stackSize, metered.routing().stackSize);
		assertArrayEquals(Arrays.copyOf(ordinary.routing().stack, ordinary.routing().stackSize),
			Arrays.copyOf(metered.routing().stack, metered.routing().stackSize));
	}

	@Test
	void oneByteShortAndCancellationReturnTheDirectory() {
		var refused = new Owner();
		refused.limit = COLUMNS + PAGES - 1;
		assertSame(refused.refusal, assertThrows(RuntimeException.class, () -> FastPreparation.solve(dense(refused))));
		assertEquals(List.of(COLUMNS + DIRECTORY, COLUMNS + PAGES, 0L), refused.requests);
		assertEquals(0, refused.current);
		var cancelled = new Owner();
		cancelled.cancelAfterDirectory = true;
		assertThrows(CancellationException.class, () -> FastPreparation.solve(dense(cancelled)));
		assertEquals(List.of(COLUMNS + DIRECTORY, 0L), cancelled.requests);
		assertEquals(0, cancelled.current);
	}

	@Test
	void aRefusedPlaningPassReturnsWhatItHeld() {
		// The first amount after the pages of the traversals have gone.
		var refused = new Owner() {
			@Override public void fastStackBytes(long bytes) {
				if (this.requests.contains(0L)) this.limit = 0;
				super.fastStackBytes(bytes);
			}
		};
		assertSame(refused.refusal, assertThrows(RuntimeException.class, () -> FastPreparation.solve(dense(refused))));
		assertEquals(COLUMNS + PLANING, refused.requests.getLast());
		assertEquals(0, refused.current);
	}

	@Test
	void failedAllocationCancelsOnlyThePendingPageAndCountsMaskedRunoffOnce() {
		var owner = new Owner();
		var in = dense(owner);
		var terrain = new ErosionState(new Lattice(SIDE, SIDE, 8), in.baseElevation, in.owned,
			in.erodibility, in.rain, in.rain.clone(), 0);
		try (var lease = new StackWorkspace(in, terrain)) {
			lease.initial(terrain, LakeRouting.Basins.EMPTY);
			lease.reserveRequired(DIRECTORY);
			lease.allocated(DIRECTORY);
			lease.reserveRequired(1_072);
			lease.cancelReservation(1_072);
			lease.retire(DIRECTORY);
		}
		long directory = COLUMNS + 21_360 + DIRECTORY;
		assertEquals(List.of(directory, directory + 1_072, directory, 0L), owner.requests);
	}

	@Test
	void lakeRebuildsKeepThePagesAndPlaningBorrowsAfterThem() {
		var owner = new Owner();
		var dry = FastLakeWaterTest.bowl(0.001f, 1);
		var metered = new HydrologyInput(dry.originX, dry.originZ, dry.spacing, dry.width, dry.height,
			dry.seaLevel, dry.baseElevation, dry.nodeKind, dry.owned, dry.erodibility, dry.rain,
			dry.erosion, dry.network, dry.read, owner, null, dry.boundaryMode);
		var expected = FastPreparation.solve(dry);
		var actual = FastPreparation.solveDetailed(metered);
		assertEquals(expected.contentHash, actual.result().contentHash);
		assertEquals(0, actual.routing().retainedStackScratchBytes());
		assertTrue(owner.requests.stream().anyMatch(bytes -> bytes > (long) FastPreparation.BYTES_PER_NODE * dry.owned.length));
		// Traversal, planing and the writer's ocean mask each return a separate grant.
		assertEquals(3, owner.requests.stream().filter(bytes -> bytes == 0).count());
		assertEquals(0, owner.current);
	}

	@Test
	void noStepAsksForMoreThanTheForecastOfItsLandAndLakes() {
		int side = 300, nodes = side * side;
		for (boolean sediment : new boolean[] {false, true}) {
			for (var regions : List.of(HeapRegions.NONE, new HeapRegions(8L * nodes))) {
				var owner = new OwnerInRegions(regions);
				var solved = FastRealistic.solve(QuickSolveMemoryTest.hollows(side, sediment, 4, owner));
				int land = solved.terrain().activeCount, wet = solved.conditioning().lakeNodes;
				assertTrue(wet > 1_000 && solved.terrain().lakeCount > 10, () -> "only " + wet + " lake nodes");
				long asked = owner.requests.stream().mapToLong(Long::longValue).max().orElseThrow();
				long forecast = StackWorkspace.most(nodes, land, wet, 1.0, regions);
				assertTrue(asked <= forecast && asked > forecast * 3 / 4, () -> asked + " bytes asked for, " + forecast + " foreseen");
			}
		}
	}

	@Test
	void theRingsOfWideValleysTakeNoMoreThanTheirForecast() {
		checkRings();
		FastCoursesTest.with(RiverPieces.FLOORS, () -> {
			checkRings();
			return null;
		});
	}

	private static void checkRings() {
		for (double valleyWidth : new double[] {1.0, PublicSettings.VALLEY_WIDTH_MAX}) {
			var owner = new Owner();
			var usual = QuickSolveMemoryTest.hollows(300, false, 4, owner);
			var erosion = usual.erosion.toBuilder()
				.set("floodplainWidthFactor", Double.toString(usual.erosion.floodplainWidthFactor * valleyWidth)).build();
			var solved = FastRealistic.solve(new HydrologyInput(usual.originX, usual.originZ, usual.spacing, usual.width, usual.height,
				usual.seaLevel, usual.baseElevation, usual.nodeKind, usual.owned, usual.erodibility, usual.rain,
				erosion, usual.network, usual.read, owner, null, usual.boundaryMode));
			// The pass begins where the traversals have given everything back, and asks for its columns first.
			var after = owner.requests.subList(owner.requests.indexOf(0L) + 1, owner.requests.size());
			var pass = after.subList(0, after.indexOf(0L));
			long rings = pass.stream().mapToLong(Long::longValue).max().orElseThrow() - pass.getFirst();
			long forecast = StackWorkspace.rings(solved.terrain().activeCount, valleyWidth);
			assertTrue(rings > 0 && rings <= forecast, () -> rings + " bytes of rings at width " + valleyWidth + ", " + forecast + " foreseen");
		}
	}

	@Test
	void theCoursesTakeNoMemoryToFindOutWhatTheSolveHolds() {
		var threads = ManagementFactory.getPlatformMXBean(ThreadMXBean.class);
		assumeTrue(threads != null && threads.isThreadAllocatedMemorySupported() && threads.isThreadAllocatedMemoryEnabled());
		int side = 300, nodes = side * side;
		var owner = new Owner();
		var input = QuickSolveMemoryTest.hollows(side, true, 4, owner);
		var solved = FastRealistic.solve(input);
		assertFalse(solved.network().streams.isEmpty());
		owner.requests.clear();

		long before = threads.getCurrentThreadAllocatedBytes();
		var account = StackWorkspace.courses(input, solved.terrain(), solved.network());
		long taken = threads.getCurrentThreadAllocatedBytes() - before;
		assertEquals(List.of(), owner.requests);
		// One column of a routing alone has a byte a node.
		assertTrue(taken < nodes, () -> taken + " bytes that nobody has asked for");

		account.accept(1);
		long stated = owner.requests.getLast() - 1, held = QuickSolveMemoryTest.heldAtTheCourses(input, solved);
		assertTrue(stated >= held && stated * 4 / 5 < held, () -> stated + " bytes stated, " + held + " held");
		account.accept(1);
		account.accept(0);
		account.accept(0);
		assertEquals(List.of(stated + 1, 0L), owner.requests);
	}
}
