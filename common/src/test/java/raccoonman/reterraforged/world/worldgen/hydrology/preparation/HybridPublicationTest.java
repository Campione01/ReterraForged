package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.*;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.*;

import static org.junit.jupiter.api.Assertions.*;

class HybridPublicationTest {
	@Test void exactTilesIncludeTheClosedShoreDiskAcrossNegativeCoordinates() {
		var a = new LakeShoreRefinement.WetColumn(-2, -2, 75, 74, 76, 0);
		var rows = List.of(a, a, new LakeShoreRefinement.WetColumn(3202, 2, 75, 74, 76, 0));
		var grid = HybridPublication.ShoreGrid.enclosing(rows, 2, 32, SolveControl.NONE);
		long[] bits = new long[grid.words()];
		grid.index(rows, 2, 32, bits, SolveControl.NONE);
		assertEquals(4, Arrays.stream(bits).map(Long::bitCount).sum());
		assertTrue(grid.contains(bits, -1, -1));
		assertTrue(grid.contains(bits, -1, 0));
		assertTrue(grid.contains(bits, 0, -1));
		assertTrue(grid.contains(bits, 100, 0));
		assertFalse(grid.contains(bits, 0, 0));
		assertFalse(grid.contains(bits, -2, 0));
		assertFalse(grid.contains(bits, 101, -1));
	}

	private static SolveControl cancelAfter(int checks) {
		return new SolveControl() {
			int remaining = checks;
			@Override public boolean cancelled() { return --remaining == 0; }
			@Override public void progress(String stage, double fraction) {}
		};
	}

	@Test void bothShorePassesPollAcrossDuplicateTileRuns() {
		var shore = Collections.nCopies(8193, new LakeShoreRefinement.WetColumn(0, 0, 75, 74, 76, 0));
		assertThrows(CancellationException.class, () -> HybridPublication.ShoreGrid.enclosing(shore, 2, 32, cancelAfter(2)));
		var grid = HybridPublication.ShoreGrid.enclosing(shore, 2, 32, SolveControl.NONE);
		assertEquals(1, grid.words());
		assertThrows(CancellationException.class, () -> grid.index(shore, 2, 32, new long[1], cancelAfter(2)));
	}

	@Test void failedConstructionReturnsReservedAndAllocatedPartsSeparately() {
		TestContexts.bootstrapMinecraft();
		var terrain = CanonicalWorldFixture.context(TestContexts.preset(), 0, (x, z) -> true, new AtomicInteger());
		var account = new BlockCompositionAssembly.Lease() {
			long capacity, live;
			int released, retired;
			@Override public void reserveRequired(String part, long bytes) { capacity += bytes; }
			@Override public void allocated(String part, long bytes) {
				if (part.equals("publication-consumed")) throw new IllegalStateException("base grant");
				live += bytes;
			}
			@Override public void releaseReserved(String part, long bytes) { released++; capacity -= bytes; }
			@Override public void retire(String part, long bytes) { retired++; live -= bytes; capacity -= bytes; }
		};
		try (var reader = reader()) {
			assertThrows(CancellationException.class,
				() -> new HybridPublication(terrain, marks(), reader, 32, account, cancelAfter(1)));
			assertEquals(1, account.released);
			assertEquals(0, account.capacity);
			assertEquals(0, account.retired);
			var refused = assertThrows(IllegalStateException.class,
				() -> new HybridPublication(terrain, marks(), reader, 32, account, SolveControl.NONE));
			assertEquals("base grant", refused.getMessage());
			assertEquals(2, account.released);
			assertEquals(1, account.retired);
			assertEquals(0, account.capacity);
			assertEquals(0, account.live);
		} finally {
			terrain.close();
		}
	}

	private static FluvialOverlay marks() {
		return new FluvialOverlay() {
			@Override public boolean owns(float x, float z) { return true; }
			@Override public void mark(Cell cell, float x, float z) { cell.erosionMask = x == 0; }
			@Override public boolean compose(Cell cell, float x, float z) { throw new AssertionError(); }
		};
	}

	private static Source source() {
		return new Source() {
			@Override public Site exactSample(int x, int z) {
				return new Site(x, z, new Sample(1, 1), Kind.OWNED, Round6Contracts.Terminal.NONE, Round6Contracts.NO_KEY);
			}
			@Override public Coverage coverage(Bounds b) { return new Coverage(b.area(), 0, 0, 0); }
			@Override public Crossing crossing(Leaf a, Leaf b) { throw new AssertionError(); }
		};
	}

	private static FluvialReader reader() {
		byte[] flags = new byte[StoredForm.EDGE * StoredForm.EDGE];
		Arrays.fill(flags, (byte) StoredForm.OWNED);
		var tile = new StoredForm.Tile(0, 0, new short[flags.length], null, flags, null);
		var channels = ChannelVectors.of(new int[]{0}, new float[0], new float[0], new float[0], new float[0],
			new float[0], new int[0], new int[0], new byte[0], new float[0], new int[0], -64, -64, 4, 4, new int[17], new int[0]);
		var form = new StoredForm(new StoredForm.Header(StoredForm.VERSION, -64, -64, 1, 128, 128, 63, new ReadParameters()),
			new StoredForm.Tile[]{tile}, channels);
		return new FluvialReader(form);
	}

	@Test void masksAndTheLargerRendererAreIncludedInBothPageBudgets() {
		var layout = new NativeAdaptivePlacementBase.Layout(3, 2, 2);
		long mask = BlockCompositionAssembly.Lease.array(8L * 256);
		long dry = BlockCompositionAssembly.dryBufferBytes();
		long tile = 32L << 20;
		long normal = NativePublicationSurvey.requiredBytes(layout, tile, 100, 2000, 0, dry, false);
		assertEquals(normal + (100 + 3073) * mask,
			NativePublicationSurvey.requiredBytes(layout, tile, 100, 2000, 0, dry, true));
		var lane = NativePublicationSurvey.nativeLane(0, layout);
		long extra = LightPublicationBase.workspaceBytes(128) + lane.cacheBytes() - lane.totalBytes();
		assertTrue(extra > 0);
		assertEquals(NativePublicationSurvey.boundedBytes(layout, 0, false) + (3073 + 16) * mask + extra,
			NativePublicationSurvey.boundedBytes(layout, 0, true));
	}

	@Test void theLastLightMaskDecidesWhetherThePlanFits() {
		TestContexts.bootstrapMinecraft();
		var terrain = CanonicalWorldFixture.context(TestContexts.preset(), 0, (x, z) -> true, new AtomicInteger());
		var layout = new NativeAdaptivePlacementBase.Layout(1, 1, 1);
		long tile = NativeAdaptivePlacementBase.tileWorkspaceBytes(terrain, layout);
		long page = 768 + 16 * 12 + 64 + BlockCompositionAssembly.Lease.array(8L * 16);
		long window = NativePublicationSurvey.boundedBytes(layout, tile, true);
		long exact = window - 12_800 - 768 - 16 * (page + 4096) + 2 * (page + 5 * 4);
		try (var reader = reader(); var pool = new RowParallel(1)) {
			for (long limit : new long[]{exact, exact - 1}) {
				var memory = new PublicationMemory() {
					@Override public long surveyLimit() { return limit; }
					@Override public boolean reserve(long bytes) { return true; }
				};
				try (var scan = new NativePublicationSurvey(terrain, marks(), layout, source(), ignored -> true,
						pool, SolveControl.NONE, memory)) {
					scan.enableHybrid(terrain, reader);
					scan.request(8, 8);
					scan.request(8, 8);
					scan.request(40, 8);
					assertEquals(limit < exact, scan.batchProfiles());
				}
			}
		} finally {
			terrain.close();
		}
	}

	@Test void bindingCannotSpendNamedPartsOnThePrimaryPlanOrReplay() {
		TestContexts.bootstrapMinecraft();
		var terrain = CanonicalWorldFixture.context(TestContexts.preset(), 0, (x, z) -> true, new AtomicInteger());
		var layout = new NativeAdaptivePlacementBase.Layout(1, 1, 1);
		class Account implements PublicationMemory, BlockCompositionAssembly.Lease {
			long limit = Long.MAX_VALUE;
			int submitted;
			@Override public boolean reserve(long bytes) { return true; }
			@Override public long surveyLimit() { return limit; }
			@Override public void outputCounts(BlockCompositionAssembly.OutputCounts counts) {
				submitted++;
				limit = 128L << 20; // Includes the material and consumed-column budgets.
			}
		}
		try (var reader = reader(); var pool = new RowParallel(1)) {
			for (boolean early : new boolean[]{true, false}) {
				var account = new Account();
				try (var scan = new NativePublicationSurvey(terrain, marks(), layout, source(), ignored -> true,
						pool, SolveControl.NONE, account)) {
					scan.enableHybrid(terrain, reader);
					var geometry = new BlockCompositionAssembly.Geometry(2, 1, 2);
					if (early) scan.outputCounts(geometry);
					for (int i = 0; i < 100; i++) scan.request(i * 32 + 8, 8);
					assertEquals(early, scan.batchProfiles());
					if (early) assertFalse(scan.reserve(1), "a full batch already owns the lookup window");
					else scan.outputCounts(new BlockCompositionAssembly.Planned(geometry, 100));
					assertEquals(early ? 1 : 0, account.submitted, "an oversized resident plan cannot upgrade");
				}
			}
		} finally {
			terrain.close();
		}
	}

	@Test void onlyNumericConsumptionBecomesAStoredPlacement() {
		TestContexts.bootstrapMinecraft();
		var terrain = CanonicalWorldFixture.context(TestContexts.preset(), 0, (x, z) -> true, new AtomicInteger());
		var layout = new NativeAdaptivePlacementBase.Layout(1, 1, 1);
		try (var reader = reader(); var pool = new RowParallel(1);
			 var scan = new NativePublicationSurvey(terrain, marks(), layout, source(), ignored -> true, pool, SolveControl.NONE, n -> true)) {
			scan.enableHybrid(terrain, reader);
			scan.request(1, 1);
			scan.prepare();
			assertTrue(scan.finiteHeight(2, 1));
			assertTrue(scan.finiteHeight(45, 6));
			var probe = new PublicationSurvey.Probe();
			assertEquals(scan.candidateHeight(2, 1, probe), probe.pending);
			assertEquals(scan.candidateHeight(1, 2, probe), probe.pending);
			scan.consumeCandidate(1, 2, probe.pending);
			scan.candidateHeight(0, 1, probe);
			assertTrue(Double.isNaN(probe.pending));
			assertTrue(Double.isFinite(scan.height(0, 1)));
			var q = new NativeQ4Placement(terrain.levels);
			int expected = q.solidTopY(scan.height(1, 1));
			assertTrue(Double.isFinite(scan.height(45, 7)));
			var result = scan.finish(BlockFacts.EMPTY, q);
			assertEquals(3, result.columns().size());
			assertNotNull(result.column(1, 2));
			assertEquals(expected, result.column(1, 1).solidTopY());
			assertNotNull(result.column(45, 7));
			assertNull(result.column(2, 1));
			assertNull(result.column(0, 1));
			assertNull(result.column(45, 6));
		} finally {
			terrain.close();
		}
	}
}
