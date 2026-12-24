package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static java.lang.Double.doubleToRawLongBits;
import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.WorldFilters;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialMarks;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Size;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.generation.TileGenerator;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.SharedRowBatches;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.*;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.LiveSolveControl;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RowParallel;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

/** Placement pages are handed out one by one. Neither the lanes nor their number may show in a page. */
class PlacementLanesTest {
	private enum Pool {
		/** PREPARATION is the pool of a real solve: the shared leaves behind the progress of the native census. */
		PLAIN, CONTROLLED, SHARED, PREPARATION;

		RowParallel open(int threads, LiveSolveControl live) {
			return switch (this) {
				case PLAIN -> new RowParallel(threads);
				case CONTROLLED -> new RowParallel(threads, null, live);
				case SHARED -> new RowParallel(threads, SharedRowBatches.factory(live, null), live);
				case PREPARATION -> {
					var progress = new NativeCensusProgress(SharedRowBatches.factory(live, null), live,
						new PreparationLattice(-128, -128, 16, 33, 33, true));
					progress.begin();
					yield new RowParallel(threads, progress, live);
				}
			};
		}
	}

	private static LiveSolveControl allow(int workers) {
		return new LiveSolveControl() {
			@Override public int checkpoint(boolean await) { return workers; }
			@Override public int threadPriority() { return Thread.NORM_PRIORITY; }
			@Override public boolean cancelled() { return false; }
			@Override public void progress(String stage, double fraction) {}
		};
	}

	private static final Source OWNED = new Source() {
		@Override public Site exactSample(int x, int z) {
			return new Site(x, z, new Sample(1, 1), Kind.OWNED, Round6Contracts.Terminal.NONE, Round6Contracts.NO_KEY);
		}
		@Override public Coverage coverage(Bounds b) { throw new AssertionError(); }
		@Override public Crossing crossing(Leaf a, Leaf b) { throw new AssertionError(); }
	};

	@BeforeAll
	static void bootstrap() { TestContexts.bootstrapMinecraft(); }

	@ParameterizedTest
	@EnumSource(Pool.class)
	void aSlowPageHoldsOnlyItsOwnLane(Pool pool) {
		int pages = 9;
		var size = Size.blocks(1, 1);
		var others = new CountDownLatch(pages - 1);
		var renderers = new AtomicInteger();
		var live = allow(2);
		try (var rows = pool.open(2, live);
		     var scan = new NativePublicationSurvey(size, 1, OWNED, box -> true, rows, pool == Pool.PLAIN ? SolveControl.NONE : live,
				ignored -> true, 8192, () -> {
					renderers.incrementAndGet();
					var busy = new AtomicBoolean();
					return (page, check) -> {
						assertTrue(busy.compareAndSet(false, true), "two pages in one workspace");
						if (page.x == 0) {
							try {
								if (!TestDeadlines.await(others, 10, TimeUnit.SECONDS)) throw new CancellationException("the other lane waited");
							} catch (InterruptedException interrupted) {
								Thread.currentThread().interrupt();
								throw new CancellationException("interrupted");
							}
						}
						java.util.Arrays.fill(page.values, page.x);
						busy.set(false);
						if (page.x != 0) others.countDown();
					};
				}, (x, z) -> fail("scalar read"))) {
			var shore = scan.shoreline();
			for (int i = 0; i < pages; i++) shore.seed(i * size.size(), 0, 63);
			shore.renderSeeds();
			assertEquals(2, renderers.get());
			for (int i = 0; i < pages; i++) assertEquals(i, shore.height(i * size.size() + 3, 5));
		}
	}

	@ParameterizedTest
	@EnumSource(value = Pool.class, names = {"CONTROLLED", "SHARED", "PREPARATION"})
	void aPauseAndALowerAllowanceHoldTheNextTask(Pool pool) {
		int lanes = 4, count = 400, pauseAt = 40;
		var allowance = new AtomicInteger(lanes);
		var started = new AtomicInteger();
		var running = new AtomicInteger();
		var startedAtPause = new AtomicInteger(-1);
		var resumed = new AtomicBoolean();
		var most = new AtomicInteger();
		var live = new LiveSolveControl() {
			@Override public int checkpoint(boolean await) {
				if (await && allowance.get() == 0) {
					assertEquals(0, running.get(), "a pause waits for the running tasks");
					// Each of the other lanes may have been admitted to one more task before the pause.
					assertTrue(started.get() <= startedAtPause.get() + lanes - 1, started + " tasks started, pause after " + startedAtPause);
					resumed.set(true);
					allowance.set(1);
				}
				return allowance.get();
			}
			@Override public int threadPriority() { return Thread.NORM_PRIORITY; }
			@Override public boolean cancelled() { return false; }
			@Override public void progress(String stage, double fraction) {}
		};
		try (var rows = pool.open(16, live)) {
			rows.forLanes(lanes, count, (lane, index) -> {
				int number = started.incrementAndGet(), now = running.incrementAndGet();
				if (resumed.get()) most.accumulateAndGet(now, Math::max);
				if (number == pauseAt) {
					allowance.set(0);
					startedAtPause.set(started.get());
				}
				Thread.yield();
				running.decrementAndGet();
			});
		}
		assertTrue(resumed.get(), "the pause came after the last task");
		assertEquals(count, started.get());
		assertEquals(1, most.get(), "tasks at once after the allowance fell to one");
	}

	@ParameterizedTest
	@EnumSource(value = Pool.class, names = {"CONTROLLED", "SHARED", "PREPARATION"})
	void lanesStayBelowTheirLimitWhileTheAllowanceMoves(Pool pool) {
		int[] allowances = {7, 2, 0, 1, 16, 3, 0, 5};
		var probes = new AtomicInteger();
		var running = new AtomicInteger();
		var parked = new AtomicInteger();
		var live = new LiveSolveControl() {
			@Override public int checkpoint(boolean await) {
				int now = allowances[Math.floorMod(probes.getAndIncrement() / 11, allowances.length)];
				if (!await) return now;
				assertEquals(0, running.get(), "a pause waits for the running pages");
				parked.incrementAndGet();
				return Math.max(1, now);
			}
			@Override public int threadPriority() { return Thread.NORM_PRIORITY; }
			@Override public boolean cancelled() { return false; }
			@Override public void progress(String stage, double fraction) {}
		};
		int lanes = 3, count = 600;
		var held = new AtomicIntegerArray(lanes);
		var visits = new AtomicIntegerArray(count);
		try (var rows = pool.open(16, live)) {
			rows.forLanes(lanes, count, (lane, index) -> {
				running.incrementAndGet();
				assertEquals(1, held.incrementAndGet(lane), "lane in use");
				visits.incrementAndGet(index);
				Thread.yield();
				held.decrementAndGet(lane);
				running.decrementAndGet();
			});
		}
		assertTrue(parked.get() > 0, "the allowances include pauses");
		for (int i = 0; i < count; i++) assertEquals(1, visits.get(i));
	}

	/** Channels and lakes lock their cells against the filters, as the fluvial overlay does; the last strip is not owned. */
	private static FluvialOverlay placement() {
		return new FluvialOverlay() {
			@Override public boolean owns(float x, float z) { return Math.floorMod((int) x, 97) < 80; }
			@Override public boolean suppressesLegacyRivers(Cell cell, float x, float z) { return Math.floorMod((int) z, 53) < 9; }
			@Override public void mark(Cell cell, float x, float z) {
				int band = Math.floorMod((int) x + 2 * (int) z, 61);
				if (band < 3) FluvialMarks.channel(cell, band * 5.0F);
				else if (band < 6) FluvialMarks.lake(cell, band == 4, 0.3F);
				else if (band < 9) FluvialMarks.floodplain(cell);
			}
			@Override public boolean compose(Cell cell, float x, float z) { throw new AssertionError(); }
		};
	}

	@Test
	void shorePagesEqualTheTilesOfTheFormerPathForOneAndSixteenWorkers() {
		var preset = TestContexts.preset();
		var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42, 1, 1, 1, null);
		var layout = new NativeAdaptivePlacementBase.Layout(1, 1, 1);
		var overlay = placement();
		try {
			var tiles = new ArrayList<int[]>();
			for (int[] site : new int[][]{{0, 0}, {-41, 63}, {150, -90}}) {
				for (int z = 0; z < 2; z++) for (int x = 0; x < 3; x++) tiles.add(new int[]{site[0] + x, site[1] + z});
			}
			long[] expected = former(context, layout, overlay, tiles);
			for (int workers : new int[]{1, 16}) {
				var live = allow(workers);
				try (var rows = Pool.SHARED.open(workers, live);
				     var scan = new NativePublicationSurvey(context, overlay, layout, OWNED, box -> true, rows, live, bytes -> true)) {
					var shore = scan.shoreline();
					int side = layout.blocks().size();
					for (int[] tile : tiles) shore.seed(tile[0] * side + 1, tile[1] * side + 2, 63);
					shore.renderSeeds();
					int at = 0;
					for (int[] tile : tiles) {
						for (int z = 0; z < side; z++) for (int x = 0; x < side; x++) {
							assertEquals(expected[at++], doubleToRawLongBits(shore.height(tile[0] * side + x, tile[1] * side + z)),
								workers + " workers, tile " + tile[0] + "," + tile[1] + " at " + x + "," + z);
						}
					}
				}
			}
		} finally {
			context.close();
		}
	}

	/** One tile after the other through the whole cell tile and the object filters. */
	private static long[] former(GeneratorContext context, NativeAdaptivePlacementBase.Layout layout, FluvialOverlay overlay, List<int[]> tiles) {
		Size size = layout.blocks();
		int side = size.size(), at = 0;
		var bits = new long[tiles.size() * side * side];
		var filters = new WorldFilters(context);
		try {
			var generator = new TileGenerator(context.generator.getHeightmap(), filters, layout.tileSize(), layout.borderChunks(),
				layout.batchCount());
			for (int[] position : tiles) {
				try (var tile = generator.generatePlacementBase(position[0], position[1], overlay, () -> {})) {
					for (int z = 0; z < side; z++) for (int x = 0; x < side; x++) {
						float height = tile.getCellRaw(size.border() + x, size.border() + z).height;
						bits[at++] = doubleToRawLongBits(height * (double) context.levels.worldHeight);
					}
				}
			}
			return bits;
		} finally {
			filters.close();
		}
	}
}
