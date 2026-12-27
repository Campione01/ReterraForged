package raccoonman.reterraforged.world.worldgen.hydrology.preparation.fast;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CancellationException;

import org.junit.jupiter.api.Test;

import it.unimi.dsi.fastutil.Hash;
import it.unimi.dsi.fastutil.HashCommon;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.*;

import static org.junit.jupiter.api.Assertions.*;

@org.junit.jupiter.api.extension.ExtendWith(raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverLine.class)
class LakeWaterBalanceStartsTest {
	private static final String STARTS = "rtf.fluvial." + RiverPieces.STARTS.key();
	private static final int SLOTS = HashCommon.arraySize(Hash.DEFAULT_INITIAL_SIZE, Hash.DEFAULT_LOAD_FACTOR);
	private static final int DONORS = HashCommon.maxFill(SLOTS, Hash.DEFAULT_LOAD_FACTOR) + 1;
	private static final HeapRegions REGIONS = new HeapRegions(512);
	private static final long FIRST = 2 * REGIONS.array(Integer.BYTES * (SLOTS + 1L));
	private static final long SECOND = 2 * REGIONS.array(Integer.BYTES * (2L * SLOTS + 1));
	private static final long MAP = StackWorkspace.RETREAT_MAP_BYTES;

	@Test void dryDonorsStayPaidThroughPlaningAndReturnTheirWaterOnce() {
		FastCoursesTest.with(RiverPieces.STARTS, () -> {
			try (var chain = new DryChain()) {
				chain.switchOffAtGrant = true;
				chain.dry();
				assertEquals(DONORS, chain.state.retreatedDischarge.size());
				assertEquals(List.of(chain.before + MAP + FIRST, chain.before + MAP + FIRST + SECOND,
					chain.before + MAP + SECOND), chain.requests);
				assertEquals(0f, chain.flow.area[chain.head]);
				chain.workspace.finishTraversal();
				chain.workspace.beforePlaning(chain.state, chain.basins);
				chain.workspace.planed();
				long held = chain.current;
				assertTrue(held >= MAP + SECOND);
				chain.flow.buildStack(chain.state, chain.rows);
				chain.workspace.finishTraversal();
				assertEquals(held, chain.current);
				assertFalse(chain.requests.contains(0L));
				System.setProperty(STARTS, "true");
				LakeWaterBalance.channels(chain.input, chain.state, chain.flow, chain.workspace);
				assertNull(chain.state.retreatedDischarge);
				assertEquals(0, chain.current);
				for (int node = chain.head; node < chain.sink; node++) {
					assertEquals(500_000f, chain.flow.area[node]);
					assertFalse(chain.state.starts.drawn(node));
				}
			}
			return null;
		});
	}

	@Test void refusalOfEitherTableAndCancellationReturnAllTheWaterStorage() {
		FastCoursesTest.with(RiverPieces.STARTS, () -> {
			for (long growth : new long[] {0, SECOND}) {
				var chain = new DryChain();
				chain.limit = chain.before + MAP + FIRST + growth - 1;
				try (chain) {
					assertSame(chain.refusal, assertThrows(RuntimeException.class, chain::dry));
					assertEquals(chain.limit + 1, chain.requests.getLast());
					assertEquals(growth == 0, chain.state.retreatedDischarge == null);
				}
				assertNull(chain.state.retreatedDischarge);
				assertEquals(0, chain.current);
			}
			var cancelled = new DryChain();
			assertThrows(CancellationException.class, () -> {
				try (cancelled) {
					cancelled.dry();
					cancelled.workspace.finishTraversal();
					cancelled.workspace.beforePlaning(cancelled.state, cancelled.basins);
					cancelled.cancel = true;
					cancelled.check();
				}
			});
			assertNull(cancelled.state.retreatedDischarge);
			assertEquals(0, cancelled.current);
			return null;
		});
	}

	@Test void startsOffPrunesWithoutBorrowingAndFansKeepTheirRecomputedWater() {
		FastCoursesTest.with(RiverPieces.STARTS, () -> {
			try (var chain = new DryChain()) {
				chain.dry();
				chain.workspace.finishTraversal();
				chain.state.fans = new RiverFans.Report();
				chain.flow.area[chain.head] = 123;
				LakeWaterBalance.channels(chain.input, chain.state, chain.flow, chain.workspace);
				assertEquals(123f, chain.flow.area[chain.head]);
				assertNull(chain.state.retreatedDischarge);
				assertEquals(0, chain.current);
			}
			System.setProperty(STARTS, "false");
			try (var chain = new DryChain()) {
				chain.dry();
				assertEquals(0f, chain.flow.area[chain.head]);
				assertNull(chain.state.retreatedDischarge);
				assertTrue(chain.requests.isEmpty());
			}
			return null;
		});
	}

	/** A single exposed sink large enough to absorb the entire chain's discharge. */
	private static final class DryChain implements SolveControl, FastRealistic.StackOwner, ErosionSolver.MaterialLease, AutoCloseable {
		final Lattice grid = new Lattice(DONORS + 3, 5, 2048);
		final int head = 2 * grid.width + 1, sink = head + DONORS;
		final LakeRouting.Basins basins = new LakeRouting.Basins(new int[] {sink}, new int[] {0, 1}, new int[] {sink});
		final RowParallel rows = new RowParallel(1);
		final List<Long> requests = new ArrayList<>();
		final RuntimeException refusal = new RuntimeException("FAST coarse limit");
		final ErosionState state;
		final HydrologyInput input;
		final StackWorkspace workspace;
		final FlowRouting flow;
		final long before;
		long current, limit = Long.MAX_VALUE;
		boolean switchOffAtGrant, cancel;

		DryChain() {
			float[] base = new float[grid.size], rock = new float[grid.size], rain = new float[grid.size], runoff = new float[grid.size];
			byte[] land = new byte[grid.size];
			Arrays.fill(land, head, sink + 1, HydrologyInput.LAND);
			Arrays.fill(rock, 1);
			Arrays.fill(rain, 0.25f);
			Arrays.fill(base, head, sink, 30);
			runoff[head] = (float) (500_000 / grid.cellArea());
			state = new ErosionState(grid, base, land, rock, rain, runoff, 0);
			state.lakeId.set(sink, state.addLake(16, sink + 1));
			state.flags[sink] |= NodeFlags.LAKE;
			state.z[sink] = 16;
			input = new HydrologyInput(0, 0, grid.spacing, grid.width, grid.height, 0, base, land, land, rock, rain,
				ErosionParameters.builder().build(), new ChannelNetwork.Parameters().set("areaChannel", "400000"), new ReadParameters(), this);
			workspace = new StackWorkspace(input, state);
			flow = workspace.flow();
			Arrays.fill(flow.receiver, -1);
			Arrays.fill(flow.direction, (byte) -1);
			for (int node = head; node <= sink; node++) {
				flow.receiver[node] = node + 1;
				flow.direction[node] = 0;
			}
			workspace.initial(state, basins);
			flow.buildStack(state, rows);
			workspace.settling(state, basins, null);
			before = current;
			requests.clear();
		}

		void dry() {
			var pools = LakeWaterBalance.apply(state, flow, basins, rows, input.network.areaChannel, this, null, workspace);
			assertFalse(pools[0].visible());
			assertEquals(500_000, pools[0].catchment());
		}

		@Override public HeapRegions regions() { return REGIONS; }
		@Override public boolean cancelled() { return cancel; }
		@Override public void progress(String stage, double fraction) {}
		@Override public void fastStackBytes(long bytes) {
			if (switchOffAtGrant) {
				assertNull(state.retreatedDischarge);
				System.setProperty(STARTS, "false");
				switchOffAtGrant = false;
			}
			requests.add(bytes);
			if (bytes > limit) throw refusal;
			current = bytes;
		}

		@Override public void close() {
			rows.close();
			workspace.close();
		}
	}

	@Test void theBelowLakeReachKeepsItsNewHeadAndStopsAtADrySink() {
		var grid = new Lattice(13, 9, 12);
		float[] base = new float[grid.size], ones = new float[grid.size];
		byte[] land = new byte[grid.size];
		Arrays.fill(ones, 1);
		Arrays.fill(land, HydrologyInput.LAND);
		for (int i = 0; i < grid.size; i++) base[i] = 120 - 4 * (i % grid.width);
		int head = 4 * grid.width + 6;
		var state = new ErosionState(grid, base, land, ones, ones, 62);
		state.flags[head] |= NodeFlags.LAKE_OUTLET;
		var flow = new FlowRouting(grid);
		Arrays.fill(flow.receiver, -1);
		for (int i = head + 6; i >= head; i--) {
			flow.stack[flow.stackSize++] = i;
			if (i < head + 6) flow.receiver[i] = i + 1;
			flow.area[i] = i == head ? 310_000 : 100_000;
		}
		var input = new HydrologyInput(0, 0, 12, grid.width, grid.height, 62, base, land, land, ones, ones,
			ErosionParameters.builder().build(), new ChannelNetwork.Parameters(), new ReadParameters(), SolveControl.NONE);
		FastCoursesTest.with(RiverPieces.STARTS, () -> {
			LakeWaterBalance.channels(input, state, flow);
			assertTrue(state.starts.drawn(head));
			assertTrue(state.starts.drawn(head + 5));
			flow.receiver[head + 5] = -1;
			LakeWaterBalance.channels(input, state, flow);
			assertFalse(state.starts.drawn(head));
			return true;
		});
	}
}
