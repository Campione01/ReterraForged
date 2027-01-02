package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static java.lang.Double.doubleToRawLongBits;
import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles.arrayBytes;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.function.BiPredicate;
import java.util.function.Predicate;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import raccoonman.reterraforged.data.worldgen.preset.settings.FilterSettings;
import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.WorldFilters;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialMarks;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Size;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.generation.PlacementChunks;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.generation.PlacementHeights;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.generation.TileGenerator;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.SharedRowBatches;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.*;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.LiveSolveControl;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Q4PlacementGate;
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

	@Test
	void sharedChunksFitBesideThePhacellePlanesAndSparseCore() {
		var preset = TestContexts.preset();
		preset.filters().erosion.phacelle = new FilterSettings.Phacelle();
		preset.filters().smoothing.iterations = 0;
		var layout = new NativeAdaptivePlacementBase.Layout(6, 1, 1, 5);
		var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42,
			layout.tileSize(), layout.borderChunks(), layout.batchCount(), null);
		try {
			var lane = NativePublicationSurvey.nativeLane(context, layout);
			assertEquals(245_067_776L, lane.totalBytes());
			long worker = PlacementHeights.laneBytes(1056, true) + arrayBytes(4L << 20);
			// A five-by-five square touches 322 by 322 distinct chunks including the outer border.
			for (long bytes : new long[]{lane.totalBytes(), lane.totalBytes() - lane.cacheBytes()}) {
				int capacity = layout.sharedChunks(context, bytes, 25);
				assertTrue(capacity > 0 && capacity < 322 * 322);
				long used = worker + (long) capacity * PlacementChunks.CHUNK_BYTES;
				assertTrue(used <= bytes && used + PlacementChunks.CHUNK_BYTES > bytes);
				assertEquals(capacity, layout.sharedChunks(context, bytes, Integer.MAX_VALUE));
			}
			assertEquals(66 * 66, layout.sharedChunks(context, lane.totalBytes(), 1));
			assertEquals(0, layout.sharedChunks(context, lane.totalBytes(), 0));
			assertEquals(0, layout.sharedChunks(context, 0, 25));
		} finally {
			context.close();
		}
	}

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
			int[] columns = new int[2 * pages];
			for (int i = 0; i < pages; i++) {
				columns[2 * i] = i * size.size() + 3;
				columns[2 * i + 1] = 5;
			}
			// A batch hands out all of its pages at once. The plan does it in runs, between which the progress is reported.
			scan.materialBatch(columns, columns.length, () -> {
				assertEquals(2, renderers.get());
				for (int i = 0; i < pages; i++) assertEquals(i, scan.height(i * size.size() + 3, 5));
			});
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
	private static FluvialOverlay placement() { return placement((x, z) -> false); }

	private static FluvialOverlay placement(BiPredicate<Float, Float> broken) {
		return new FluvialOverlay() {
			@Override public boolean owns(float x, float z) { return Math.floorMod((int) x, 97) < 80; }
			@Override public boolean suppressesLegacyRivers(Cell cell, float x, float z) { return Math.floorMod((int) z, 53) < 9; }
			@Override public void mark(Cell cell, float x, float z) {
				if (broken.test(x, z)) throw new IllegalStateException("broken at " + x + ", " + z);
				int band = Math.floorMod((int) x + 2 * (int) z, 61);
				if (band < 3) FluvialMarks.channel(cell, band * 5.0F);
				else if (band < 6) FluvialMarks.lake(cell, band == 4, 0.3F);
				else if (band < 9) FluvialMarks.floodplain(cell);
			}
			@Override public boolean compose(Cell cell, float x, float z) { throw new AssertionError(); }
		};
	}

	@Test
	void plannedPagesEqualTheTilesOfTheFormerPathForOneAndSixteenWorkers() {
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
					int side = layout.blocks().size();
					for (int[] tile : tiles) {
						for (int z = 0; z < side; z++) for (int x = 0; x < side; x++) scan.request(tile[0] * side + x, tile[1] * side + z);
					}
					scan.prepare();
					int at = 0;
					for (int[] tile : tiles) {
						for (int z = 0; z < side; z++) for (int x = 0; x < side; x++) {
							assertEquals(expected[at++], doubleToRawLongBits(scan.height(tile[0] * side + x, tile[1] * side + z)),
								workers + " workers, tile " + tile[0] + "," + tile[1] + " at " + x + "," + z);
						}
					}
				}
			}
		} finally {
			context.close();
		}
	}

	@Test
	void aScanReadsTheHeightsOfSingleTilesForOneAndSixteenWorkers() {
		var preset = TestContexts.preset();
		var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42, 1, 1, 1, null);
		var layout = new NativeAdaptivePlacementBase.Layout(1, 1, 1);
		var overlay = placement();
		int side = layout.blocks().size(), border = layout.blocks().border();
		// 7 by 4 tiles, more than a view keeps. Tile (1, 3) has no certificate.
		int minX = -3 * side + 5, minZ = 2 * side + 9, maxX = 4 * side - 7, maxZ = 5 * side + 3;
		Predicate<Bounds> certified = box -> box.x0() != side - border || box.z0() != 3 * side - border;
		// One column in each tile of a diagonal, also more tiles than a view keeps.
		var diagonal = new LinkedHashSet<Q4PlacementGate.Column>();
		for (int i = 0; i < 20; i++) diagonal.add(new Q4PlacementGate.Column(i * side + 10, i * side + 12));
		try {
			var expected = new ArrayList<Long>();
			for (int workers : new int[]{0, 1, 16}) {
				var live = allow(Math.max(1, workers));
				try (var rows = Pool.SHARED.open(Math.max(1, workers), live);
				     var base = new NativeAdaptivePlacementBase(context, overlay, layout, live, certified)) {
					assertFalse(base.covers(minX, minZ, maxX, maxZ));
					assertTrue(base.covers(minX, minZ, maxX, 3 * side - 1));
					var heights = new ArrayList<Long>();
					if (workers > 0) base.scan(minX, minZ, maxX, maxZ, rows);
					for (int z = minZ; z <= maxZ; z++) for (int x = minX; x <= maxX; x++) heights.add(doubleToRawLongBits(base.height(x, z)));
					long box = base.tileGenerations();
					if (workers > 0) base.scan(diagonal, 3, rows);
					for (var column : diagonal) heights.add(doubleToRawLongBits(base.height(column.x(), column.z())));
					if (workers == 0) {
						expected = heights;
						assertTrue(heights.contains(doubleToRawLongBits(Double.NaN)));
					} else {
						assertEquals(expected, heights, workers + " workers");
						assertEquals(27, box, "each certified tile once");
						assertEquals(27 + diagonal.size(), base.tileGenerations(), "only the tiles of the columns");
					}
				}
			}
		} finally {
			context.close();
		}
	}

	@Test
	void aTileThatFailsAheadThrowsOnlyWhereTheScanReadsIt() {
		var preset = TestContexts.preset();
		var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42, 1, 1, 1, null);
		var layout = new NativeAdaptivePlacementBase.Layout(1, 1, 1);
		int side = layout.blocks().size();
		int minX = -3 * side + 5, minZ = 2 * side + 9, maxX = 4 * side - 7, maxZ = 5 * side + 3;
		// The core of tile (0, 3) and the borders of (1, 3), (0, 4) and (1, 4).
		var overlay = placement((x, z) -> x == side / 2 && z == 3 * side + side / 2);
		int before = (3 * side - minZ) * (maxX - minX + 1) - minX;
		try {
			var expected = new ArrayList<Long>();
			for (int workers : new int[]{0, 1, 16}) {
				var live = allow(Math.max(1, workers));
				try (var rows = Pool.SHARED.open(Math.max(1, workers), live);
				     var base = new NativeAdaptivePlacementBase(context, overlay, layout, live, box -> true)) {
					var heights = new ArrayList<Long>();
					if (workers > 0) base.scan(minX, minZ, maxX, maxZ, rows);
					var failure = assertThrows(IllegalStateException.class, () -> {
						for (int z = minZ; z <= maxZ; z++) for (int x = minX; x <= maxX; x++) heights.add(doubleToRawLongBits(base.height(x, z)));
					});
					assertEquals("broken at 16.0, 112.0", failure.getMessage());
					assertEquals(before, heights.size(), workers + " workers, reads before the failure");
					if (workers > 0) assertEquals(14, base.tileGenerations(), "both rows were rendered ahead");
					// The other tiles of the row stay readable, the failed one fails again.
					heights.add(doubleToRawLongBits(base.height(2 * side, 3 * side)));
					assertThrows(IllegalStateException.class, () -> base.height(0, 3 * side));
					if (workers == 0) expected = heights;
					else assertEquals(expected, heights, workers + " workers");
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
