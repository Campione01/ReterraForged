package raccoonman.reterraforged.world.worldgen.hydrology.preparation.fast;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CancellationException;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelNetwork;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionState;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Lattice;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

class StackWorkspaceTest {
	private static final int SIDE = 73;
	private static final int N = SIDE * SIDE;
	// Three input float columns, two input masks, three boundary masks,
	// packed rock, five state words and flags, two empty lake arrays, three
	// lattice direction tables, the routing columns and chunk directory.
	private static final long COLUMNS = 8L * 21_360 + 7L * 5_376 + 64 + 256 + 78_976;
	private static final long DIRECTORY = 21_088;
	private static final long PAGES = DIRECTORY + 2_048L * 1_072;

	private static final class Owner implements SolveControl, FastRealistic.StackOwner {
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
		assertEquals(244_814, PAGES - 370L * N);
		assertEquals(532_622, owner.limit - 370L * N);
		assertEquals(List.of(COLUMNS + DIRECTORY, COLUMNS + PAGES, 0L), owner.requests);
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
	void lakeRebuildsKeepThePagesAndRetireOnceBeforeNetworkConstruction() {
		var owner = new Owner();
		var dry = FastLakeWaterTest.bowl(0.001f, 1);
		var metered = new HydrologyInput(dry.originX, dry.originZ, dry.spacing, dry.width, dry.height,
			dry.seaLevel, dry.baseElevation, dry.nodeKind, dry.owned, dry.erodibility, dry.rain,
			dry.erosion, dry.network, dry.read, owner, null, dry.boundaryMode);
		var expected = FastPreparation.solve(dry);
		var actual = FastPreparation.solveDetailed(metered);
		assertEquals(expected.contentHash, actual.result().contentHash);
		assertEquals(0, actual.routing().retainedStackScratchBytes());
		assertTrue(owner.requests.stream().anyMatch(bytes -> bytes > 370L * dry.owned.length));
		assertEquals(1, owner.requests.stream().filter(bytes -> bytes == 0).count());
		assertEquals(0, owner.current);
	}
}
