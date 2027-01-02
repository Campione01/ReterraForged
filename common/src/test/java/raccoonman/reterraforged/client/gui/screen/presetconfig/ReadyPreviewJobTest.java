package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialBundle;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewCoordinator;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialResult;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialResultIdentity;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.ReadyPreviewBase;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.PreviewProjection;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts;

/**
 * The progressive READY frame on a scripted source: the coarsest copy first, finer copies replacing it, exact tiles last; a superseded
 * view stops at once and never reaches the new one; nothing is sampled or opened on the thread that drives the panes. Fact views read
 * point by point, plain 3D views one batch per level.
 */
class ReadyPreviewJobTest {
	private static final PreviewProjection.Identity IDENTITY = new PreviewProjection.Identity("hash", 1L, "hash");
	private static final RenderMode MODE = RenderMode.FLUVIAL_LANDFORM;
	private static final int SIZE = 16;
	// Columns at or beyond this block own no ground.
	private static final int OWNED_BELOW = 12;
	// A cap no view of these tests reaches.
	private static final int NO_CAP = Integer.MAX_VALUE;
	private final ManualWorkers workers = new ManualWorkers();
	private final FakeSource source = new FakeSource();

	@AfterEach
	void stopThreads() {
		this.workers.close();
		this.source.tileWorker.shutdownNow();
	}

	@Test
	void cancellingDuringTheFirstFlowPassStopsTheCoursesAndPublishesNothing() throws Exception {
		var view = new ReadyPreviewBase.Viewport(0, 0, 2, SIZE, SIZE);
		var job = new ReadyPreviewJob(RenderMode.FLUVIAL_FLOW, false, view, IDENTITY, this.workers, 2, 0, NO_CAP, () -> true);
		var river = FlowLinesTest.river(6, view.step());
		this.source.beforeFlow = check -> {
			job.cancel();
			assertThrows(CancellationException.class, () -> FlowLines.Courses.of(river.vectors(), check));
			assertThrows(CancellationException.class, () -> FlowLines.of(List.of(river), view, check));
			// Even a source returning normally after cancellation must not publish.
		};
		job.begin(this.source, new Object());
		this.workers.runAll();
		assertTrue(job.cancelled());
		assertTrue(job.first().isCancelled());
		assertNull(job.latest());
		assertEquals(0, job.firstVersion());
	}

	@Test
	void theFirstCopyComesFromTheCoarsestLatticeAlone() throws Exception {
		var job = this.job(0, () -> true);
		job.begin(this.source, new Object());
		assertEquals(0, this.source.coarseCalls.get(), "begin samples nothing on the calling thread");
		this.workers.runUntil(() -> job.first().isDone());
		var first = job.first().join();
		assertEquals(4, this.source.coarseCalls.get(), "the first copy comes from the 2 by 2 lattice of a 16 pixel view alone");
		for (int z = 0; z < SIZE; z++) {
			for (int x = 0; x < SIZE; x++) {
				int sx = x - x % 8 + 4, sz = z - z % 8 + 4;
				assertEquals(coarse(sx, sz), first.colors()[z * SIZE + x], "each coarse sample fills its 8 by 8 block, at " + x + ", " + z);
			}
		}
		assertTrue(job.refining(), "finer copies are still to come");
	}

	@Test
	void finerLevelsThenExactTilesReplaceTheCopyAndTheLastCopyIsExact() throws Exception {
		var job = this.job(0, () -> true);
		job.begin(this.source, new Object());
		for (int level = 1; level < ReadyPreviewLayers.FINEST; level++) {
			long version = level + 1;
			this.workers.runUntil(() -> version(job) == version);
			var copy = job.latest().grid();
			int stride = ReadyPreviewLayers.STRIDES[level];
			for (int z = 0; z < SIZE; z++) {
				for (int x = 0; x < SIZE; x++) {
					int sx = x - x % stride + stride / 2, sz = z - z % stride + stride / 2;
					assertEquals(coarse(sx, sz), copy.colors()[z * SIZE + x], "copy " + version + " has " + stride + " by " + stride
						+ " blocks, at " + x + ", " + z);
				}
			}
		}
		this.workers.runUntil(() -> version(job) == 4);
		var fine = job.latest().grid();
		for (int z = 0; z < SIZE; z++) {
			for (int x = 0; x < SIZE; x++) {
				assertEquals(coarse(x, z), fine.colors()[z * SIZE + x], "the fourth copy samples every pixel, at " + x + ", " + z);
			}
		}
		assertEquals(SIZE * SIZE, this.source.coarseCalls.get(), "each pixel is sampled once over all levels");
		this.workers.runAll();
		assertEquals(1, this.source.requests.get(), "the exact tiles are requested once the coarse levels are done");
		assertEquals(new ReadyPreviewBase.Viewport(0, 0, 1, SIZE, SIZE), this.source.viewport, "the tiles of the job's own view");

		this.source.deliver(new ReadyPreviewBase.TileUpdate(0, 0, 8, 0, 8, 0, SIZE));
		var partial = job.latest();
		assertEquals(5, partial.version(), "a delivered tile publishes a new copy");
		assertFalse(partial.complete());
		for (int z = 0; z < SIZE; z++) {
			for (int x = 0; x < SIZE; x++) {
				int expected = x < 8 ? exact(x, z) : coarse(x, z);
				assertEquals(expected, partial.grid().colors()[z * SIZE + x], "a tile replaces its own pixels only, at " + x + ", " + z);
			}
		}
		this.source.finish();
		var last = job.latest();
		assertTrue(last.complete(), "the copy after the last tile is complete");
		assertFalse(job.refining());
		for (int z = 0; z < SIZE; z++) {
			for (int x = 0; x < SIZE; x++) {
				int at = z * SIZE + x;
				assertEquals(exact(x, z), last.grid().colors()[at], "every pixel of the complete copy is exact, at " + x + ", " + z);
				assertEquals(x < OWNED_BELOW ? value(true, x, z) : Round6Contracts.NO_Y, last.grid().solid()[at]);
			}
		}
		assertFalse(this.source.threads.contains(Thread.currentThread()), "no READY sampling on the calling thread");
	}

	@Test
	void aSupersededViewStopsAndNeverReachesTheNewView() throws Exception {
		var opened = new AtomicInteger();
		var ready = this.ready(opened);
		var refiner = new ReadyPreviewRefiner("test", 0, this.workers, 2, 0, NO_CAP);
		var old = refiner.start(ready, MODE, true, 0, 0, 1, SIZE, () -> true);
		this.workers.runUntil(() -> old.first().isDone());
		refiner.install();
		int sampledBefore = this.source.coarseCalls.get();
		long versionBefore = version(old);

		var next = refiner.start(ready, MODE, true, 1000, 0, 1, SIZE, () -> true);
		assertFalse(old.refining(), "the view on display stops refining as soon as another is asked for");
		this.workers.runUntil(() -> next.first().isDone());
		assertEquals(sampledBefore + 4, this.source.coarseCalls.get(), "a superseded job samples nothing more");
		assertEquals(versionBefore, version(old), "its copies stay as they were");
		refiner.install();
		this.workers.runAll();
		var shown = refiner.poll(ready, true);
		assertNotNull(shown);
		for (int at = 0; at < SIZE * SIZE; at++) {
			int color = shown.colors()[at];
			assertTrue(color == 0 || (color & 0xFFFF) >= 1000 << 4, "the new view holds its own samples only, at pixel " + at);
		}
		assertEquals(1, opened.get(), "both views read the one open result");
		refiner.close();
		this.workers.runAll();
		assertTrue(this.source.closed, "closing the pane closes its result");
	}

	@Test
	void aTileThatArrivesAfterTheViewChangedIsDropped() throws Exception {
		var job = this.job(0, () -> true);
		job.begin(this.source, new Object());
		this.workers.runAll();
		assertEquals(1, this.source.requests.get());
		long version = version(job);
		job.cancel();
		assertTrue(this.source.tiles.isCancelled(), "cancelling the job cancels its tile request");
		this.source.deliver(new ReadyPreviewBase.TileUpdate(0, 0, SIZE, 0, SIZE, 0, SIZE));
		assertEquals(version, version(job), "a tile in flight after the view changed publishes nothing");
		assertEquals(0, this.source.exactCalls.get(), "nor reads any exact value");
	}

	@Test
	void pollTakesEachNewerCopyOnceAndTheExactCopyAtOnce() throws Exception {
		var ready = this.ready(new AtomicInteger());
		var refiner = new ReadyPreviewRefiner("test", TimeUnit.HOURS.toMillis(1), this.workers, 2, 0, NO_CAP);
		var job = refiner.start(ready, MODE, true, 0, 0, 1, SIZE, () -> true);
		this.workers.runUntil(() -> job.first().isDone());
		refiner.install();
		assertNull(refiner.poll(ready, true), "the installed copy is not handed back");
		this.workers.runUntil(() -> version(job) == 3);
		assertNull(refiner.poll(ready, true), "finer coarse copies wait for the interval");
		this.workers.runAll();
		this.source.finish();
		assertTrue(job.latest().complete());
		var exact = refiner.poll(ready, true);
		assertNotNull(exact, "the complete copy replaces the one on display at once");
		assertSame(job.latest().grid(), exact);
		assertTrue(refiner.complete(), "the frame on display is exact");
		assertFalse(refiner.refining(), "and no longer refining");
		assertNull(refiner.poll(ready, true), "each copy is handed over once");

		var eager = new ReadyPreviewRefiner("test", 0, this.workers, 2, 0, NO_CAP);
		var second = eager.start(ready, MODE, true, 0, 0, 1, SIZE, () -> true);
		this.workers.runUntil(() -> second.first().isDone());
		eager.install();
		this.workers.runUntil(() -> version(second) == 2);
		var replaced = eager.poll(ready, true);
		assertNotNull(replaced, "poll replaces the copy on display with a newer one");
		assertSame(second.latest().grid(), replaced);
		eager.close();
	}

	@Test
	void aJobThatFinishedBeforeItsFrameWasShownStillHandsOverItsExactCopy() throws Exception {
		var ready = this.ready(new AtomicInteger());
		var refiner = new ReadyPreviewRefiner("test", TimeUnit.HOURS.toMillis(1), this.workers, 2, 0, NO_CAP);
		var job = refiner.start(ready, MODE, true, 0, 0, 1, SIZE, () -> true);
		this.workers.runAll();
		this.source.finish();
		assertTrue(job.latest().complete(), "the job is complete before its frame is shown");
		var shown = job.first().join();
		refiner.install();
		var exact = refiner.poll(ready, true);
		assertNotNull(exact, "the frame shows the first copy, so the exact copy still replaces it");
		assertNotSame(shown, exact);
		assertSame(job.latest().grid(), exact);
		assertTrue(refiner.complete(), "the frame on display is exact");
		refiner.close();
	}

	@Test
	void aResultThatIsNoLongerReadyOrWantedStopsTheFrame() throws Exception {
		var ready = this.ready(new AtomicInteger());
		var refiner = new ReadyPreviewRefiner("test", 0, this.workers, 2, 0, NO_CAP);
		var job = refiner.start(ready, MODE, true, 0, 0, 1, SIZE, () -> true);
		this.workers.runUntil(() -> job.first().isDone());
		refiner.install();
		assertTrue(refiner.refining());
		refiner.poll(ready, false);
		assertFalse(refiner.refining(), "a view that no longer shows the facts stops refining them");

		var again = refiner.start(ready, MODE, true, 0, 0, 1, SIZE, () -> true);
		this.workers.runUntil(() -> again.first().isDone());
		refiner.install();
		refiner.poll(null, true);
		assertFalse(refiner.refining(), "a result that is no longer READY stops the frame");
		this.workers.runAll();
		assertTrue(this.source.closed, "and is closed off the client thread");
	}

	@Test
	void aNewResultOpensForTheNextFrameAndTheOldOneCloses() throws Exception {
		var refiner = new ReadyPreviewRefiner("test", 0, this.workers, 2, 0, NO_CAP);
		var oldReady = this.ready(new AtomicInteger());
		var old = refiner.start(oldReady, MODE, true, 0, 0, 1, SIZE, () -> true);
		this.workers.runUntil(() -> old.first().isDone());
		refiner.install();
		var newer = new FakeSource();
		var newReady = this.ready(new AtomicInteger(), newer);
		var next = refiner.start(newReady, MODE, true, 0, 0, 1, SIZE, () -> true);
		this.workers.runAll();
		assertFalse(next.first().isCompletedExceptionally(), "the frame of the new result is not cancelled by the switch");
		assertNotNull(next.first().join(), "the new result gives the next frame");
		assertTrue(newer.coarseCalls.get() > 0, "the next frame samples the new result");
		assertTrue(this.source.closed, "the old result is closed");
		assertFalse(newer.closed);
		refiner.close();
		newer.tileWorker.shutdownNow();
	}

	@Test
	void noReadySamplingOrOpeningOnTheClientThread() throws Exception {
		var refiner = new ReadyPreviewRefiner("test", 0, this.workers, 2, 0, NO_CAP);
		var opened = new AtomicInteger();
		var ready = this.ready(opened);
		var job = refiner.start(ready, MODE, true, 0, 0, 1, SIZE, () -> true);
		assertEquals(0, opened.get(), "starting a frame opens nothing on the client thread");
		this.workers.runUntil(() -> job.first().isDone());
		refiner.install();
		this.workers.runAll();
		this.source.deliver(new ReadyPreviewBase.TileUpdate(0, 0, SIZE, 0, SIZE, 0, SIZE));
		this.source.finish();
		assertNotNull(refiner.poll(ready, true));
		assertEquals(1, opened.get());
		assertFalse(this.source.openedOn.contains(Thread.currentThread()), "the result opens off the client thread");
		assertFalse(this.source.threads.contains(Thread.currentThread()), "no READY sampling on the client thread");
		assertTrue(this.source.coarseCalls.get() > 0 && this.source.exactCalls.get() > 0);
		refiner.close();
	}

	@Test
	void withoutAReadyResultTheFirstCopyIsNoneAtOnce() {
		var refiner = new ReadyPreviewRefiner("test", 0, this.workers, 2, 0, NO_CAP);
		var job = refiner.start(null, MODE, true, 0, 0, 1, SIZE, () -> true);
		assertTrue(job.first().isDone());
		assertNull(job.first().join());
		refiner.install();
		assertFalse(refiner.refining());
		assertNull(refiner.poll(null, true));
	}

	@Test
	void aPlainViewReadsEachLevelInOneBatchAtTheCentresOfItsBlocks() throws Exception {
		var job = this.plain(() -> true);
		job.begin(this.source, new Object());
		assertEquals(0, this.source.gridSamples.get(), "begin samples nothing on the calling thread");
		this.workers.runUntil(() -> job.first().isDone());
		assertEquals(4, this.source.gridSamples.get(), "the first copy comes from one batch of the 2 by 2 lattice of a 16 pixel view");
		for (int level = 0; level <= ReadyPreviewLayers.FINEST; level++) {
			long version = level + 1;
			this.workers.runUntil(() -> version(job) == version);
			var batch = this.source.batches.get(level);
			int stride = ReadyPreviewLayers.STRIDES[level];
			assertEquals(stride, batch.stride, "level " + level + " reads every " + stride + "th pixel");
			var copy = job.latest().grid();
			for (int z = 0; z < SIZE; z++) {
				for (int x = 0; x < SIZE; x++) {
					int sx = x - x % stride + stride / 2, sz = z - z % stride + stride / 2, at = z * SIZE + x;
					int expected = sx < OWNED_BELOW ? value(false, sx, sz) : Round6Contracts.NO_Y;
					assertEquals(expected, copy.solid()[at], "copy " + version + " gives each " + stride + " by " + stride
						+ " block the solid top at its centre, at " + x + ", " + z);
					assertEquals(expected == Round6Contracts.NO_Y ? expected : expected + 1, copy.fluid()[at], "and its water top");
					assertEquals(0, copy.colors()[at], "a plain view has no fact colours");
				}
			}
		}
		assertEquals(4 + 16 + 64 + 256, this.source.gridSamples.get(), "each level reads its lattice once");
		assertEquals(0, this.source.coarseCalls.get(), "no point reads");
		this.workers.runAll();
		assertEquals(1, this.source.requests.get(), "the exact tiles follow the last batch");
		this.source.finish();
		assertTrue(job.latest().complete());
		assertFalse(this.source.threads.contains(Thread.currentThread()), "no READY sampling on the calling thread");
	}

	@Test
	void aCancelledBatchStopsAndItsValuesNeverReachTheFrame() throws Exception {
		var job = this.plain(() -> true);
		job.begin(this.source, new Object());
		assertEquals(1, this.source.batches.size());
		job.cancel();
		assertTrue(this.source.batches.get(0).cancelled, "cancelling the job cancels its batch");
		this.workers.runAll();
		assertNull(job.latest(), "the batch's values publish no copy");
		assertTrue(this.source.batches.get(0).done.isCancelled(), "the batch settled as cancelled");
		assertEquals(1, this.source.batches.size(), "and no level follows it");
		assertFalse(job.refining());

		var stopped = this.plain(() -> true);
		stopped.begin(this.source, new Object());
		this.source.batches.get(1).cancelled = true;
		this.workers.runAll();
		assertThrows(CancellationException.class, () -> stopped.first().join(), "a batch the source stopped ends the job quietly");
		assertNull(stopped.latest());

		var failing = this.plain(() -> true);
		failing.begin(this.source, new Object());
		this.source.batches.get(2).failure = new IllegalStateException("scripted failure");
		this.workers.runAll();
		var failure = assertThrows(CompletionException.class, () -> failing.first().join());
		assertSame(this.source.batches.get(2).failure, failure.getCause(), "a failed batch fails the job with its cause");
	}

	@Test
	void aBatchIsReadOnlyOnceItHasSettled() throws Exception {
		this.source.settleLater = true;
		var job = this.plain(() -> true);
		job.begin(this.source, new Object());
		this.workers.runNext();
		assertEquals(4, this.source.gridSamples.get(), "the batch has written its values");
		assertFalse(job.first().isDone(), "but nothing reads them before the batch settles");
		this.workers.runUntil(() -> job.first().isDone());
		assertEquals(value(false, 4, 4), job.first().join().solid()[0]);
	}

	@Test
	void aViewBeyondTheTileCapKeepsItsFinestCoarseLevelAsItsLastCopy() throws Exception {
		// In tiles of 4 blocks the owned columns 0 to 11 lie in 3 tiles across and the 16 rows in 4: the view needs 12 tiles.
		this.source.tileSide = 4;
		for (boolean batched : new boolean[] { false, true }) {
			String view = batched ? "plain view: " : "fact view: ";
			int requests = this.source.requests.get();
			var capped = batched ? this.plain(11, () -> true) : this.job(0, 11, () -> true);
			capped.begin(this.source, new Object());
			this.workers.runAll();
			assertEquals(requests, this.source.requests.get(), view + "a view beyond the cap requests no exact tiles");
			assertEquals(12, capped.nativeTiles(), view + "the view needs each tile that holds an owned pixel");
			assertTrue(capped.beyondTileCap());
			var last = capped.latest();
			assertEquals(4, last.version(), view + "the finest coarse level is the last copy");
			assertTrue(last.complete(), view + "and it is complete");
			assertFalse(capped.refining(), view + "so the view no longer says it is refining");
			for (int z = 0; z < SIZE; z++) {
				for (int x = 0; x < SIZE; x++) {
					int at = z * SIZE + x;
					int expected = batched ? (x < OWNED_BELOW ? value(false, x, z) : Round6Contracts.NO_Y) : coarse(x, z);
					assertEquals(expected, batched ? last.grid().solid()[at] : last.grid().colors()[at], view + "every pixel keeps the value "
						+ "its own coarse read gave, at " + x + ", " + z);
				}
			}
			assertEquals(0, this.source.exactCalls.get(), view + "and no exact value is read");

			var within = batched ? this.plain(12, () -> true) : this.job(0, 12, () -> true);
			within.begin(this.source, new Object());
			this.workers.runAll();
			assertEquals(requests + 1, this.source.requests.get(), view + "a view that needs as many tiles as the cap is refined");
			assertFalse(within.beyondTileCap());
			assertFalse(within.latest().complete());
			assertTrue(within.refining());
			within.cancel();
		}
	}

	@Test
	void aViewTheCapKeepsCoarseSaysSoOnceItsLastCopyIsInAndOnlyThen() throws Exception {
		this.source.tileSide = 4;
		var ready = this.ready(new AtomicInteger());
		var capped = new ReadyPreviewRefiner("test", 0, this.workers, 2, 0, 11);
		var job = capped.start(ready, MODE, true, 0, 0, 1, SIZE, () -> true);
		this.workers.runUntil(() -> job.first().isDone());
		capped.install();
		assertFalse(capped.coarse(), "its finer coarse levels are still to come");
		this.workers.runAll();
		assertTrue(job.beyondTileCap());
		assertNotNull(capped.poll(ready, true));
		assertFalse(capped.refining());
		assertTrue(capped.coarse(), "the view says it stays coarse");
		capped.poll(ready, false);
		assertFalse(capped.coarse(), "a view that no longer shows the facts says nothing of them");
		capped.close();

		var other = new FakeSource();
		other.tileSide = 4;
		var otherReady = this.ready(new AtomicInteger(), other);
		var within = new ReadyPreviewRefiner("test", 0, this.workers, 2, 0, 12);
		var exact = within.start(otherReady, MODE, true, 0, 0, 1, SIZE, () -> true);
		this.workers.runUntil(() -> exact.first().isDone());
		within.install();
		this.workers.runAll();
		assertFalse(within.coarse(), "a view within the cap is refined");
		other.finish();
		assertTrue(exact.latest().complete());
		assertFalse(within.coarse(), "and ends exact, not coarse");
		within.close();
		other.tileWorker.shutdownNow();
	}

	@Test
	void pairedViewsGetBothDraftsButOnlyOneExactPassEvenWhenTheFirstIsCancelled() throws Exception {
		var second = new FakeSource();
		try {
			var hold = new ReadyPreviewHold();
			var focused = this.job(0, () -> true);
			focused.begin(this.source, new Object());
			hold.afterExact(focused);
			var other = this.job(0, () -> true);
			other.begin(second, new Object(), hold.beforeExact(CompletableFuture.completedFuture(null)));
			this.workers.runAll();
			assertTrue(focused.first().isDone());
			assertTrue(other.first().isDone());
			assertEquals(1, this.source.requests.get());
			assertEquals(0, second.requests.get());
			focused.cancel();
			assertTrue(this.source.tiles.isCancelled());
			assertEquals(1, second.requests.get());
			second.finish();
			assertTrue(other.finished().isDone());
			assertTrue(other.latest().complete());
		} finally {
			second.tileWorker.shutdownNow();
		}
	}

	@Test
	void theTwoLensesMoveTogetherButKeepTheirOwnLayerAndZoom() {
		var map = new PreviewView();
		map.mode = RenderMode.ATLAS;
		var solid = new PreviewView(map);
		assertEquals(68, 1 + map.zoom * 99, 0.0001);
		assertEquals(95, 1 + solid.zoom * 99, 0.0001);
		map.look(1234, -56);
		assertEquals(1234, solid.centerX());
		solid.drag(-765.25, -811.125);
		assertEquals(-811.125, map.exactZ());
		assertEquals(-765.25, map.exactX());
		assertFalse(map.followSpawn(0, 0));
		solid.zoom = 0;
		assertEquals(68, 1 + map.zoom * 99, 0.0001);
		assertEquals(RenderMode.HYPSOMETRIC, solid.mode);
		assertEquals(RenderMode.ATLAS, map.mode);
		map.returnToSpawn();
		assertTrue(solid.followSpawn(50, 78));
		assertEquals(78, map.centerZ());
	}

	@Test
	void theNativeTilesAreThoseThatHoldAnOwnedPixelEachCountedOnce() {
		var layers = new ReadyPreviewLayers(SIZE);
		assertEquals(0, layers.nativeTiles(new ReadyPreviewBase.Viewport(0, 0, 1, SIZE, SIZE), 8), "a view that owns nothing needs no tile");
		// Pixels 3 blocks wide from block -19 across and from 8 down, in tiles of 8, so the tiles change every 2 or 3 pixels on both sides
		// of block 0; and pixels 40 blocks wide, each in a tile of its own.
		for (var view : List.of(new ReadyPreviewBase.Viewport(-19, 8.5F, 3, SIZE, SIZE), new ReadyPreviewBase.Viewport(-280, -280, 40, SIZE, SIZE))) {
			layers = new ReadyPreviewLayers(SIZE);
			var point = new ReadyPreviewLayers.Point();
			Set<Long> expected = new HashSet<>();
			for (int z = 0; z < SIZE; z++) {
				for (int x = 0; x < SIZE; x++) {
					point.clear();
					point.owned = (x * 7 + z * 3) % 5 == 0;
					layers.write(z * SIZE + x, point, false);
					if (point.owned) expected.add((long) Math.floorDiv(view.blockX(x), 8) << 32 | Math.floorDiv(view.blockZ(z), 8) & 0xFFFFFFFFL);
				}
			}
			assertEquals(expected.size(), layers.nativeTiles(view, 8), "one count for each tile that holds an owned pixel, in " + view);
			point.clear();
			for (int at = 0; at < SIZE * SIZE; at++) layers.write(at, point, true);
			assertEquals(expected.size(), layers.nativeTiles(view, 8), "exact values leave the coarse reads' ownership as it was");
		}
	}

	private ReadyPreviewJob job(float originX, BooleanSupplier current) {
		return this.job(originX, NO_CAP, current);
	}

	private ReadyPreviewJob job(float originX, int tileCap, BooleanSupplier current) {
		return new ReadyPreviewJob(MODE, true, new ReadyPreviewBase.Viewport(originX, 0, 1, SIZE, SIZE), IDENTITY, this.workers, 2, 0, tileCap,
			current);
	}

	private ReadyPreviewJob plain(BooleanSupplier current) {
		return this.plain(NO_CAP, current);
	}

	private ReadyPreviewJob plain(int tileCap, BooleanSupplier current) {
		return new ReadyPreviewJob(RenderMode.HYPSOMETRIC, true, new ReadyPreviewBase.Viewport(0, 0, 1, SIZE, SIZE), IDENTITY, this.workers, 2,
			0, tileCap, current);
	}

	private static long version(ReadyPreviewJob job) {
		var latest = job.latest();
		return latest == null ? 0 : latest.version();
	}

	// Block values are tagged with the block, so a pixel shows where and how it was sampled.
	static int value(boolean exact, int x, int z) {
		return (exact ? 1 << 22 : 0) | (x << 4) + z % 16;
	}

	static int coarse(int x, int z) {
		return x < OWNED_BELOW ? 0xFF000000 | value(false, x, z) : 0;
	}

	static int exact(int x, int z) {
		return x < OWNED_BELOW ? 0xFF000000 | value(true, x, z) : 0;
	}

	private FluvialPreviewCoordinator.ReadyFacts ready(AtomicInteger opened) {
		return this.ready(opened, this.source);
	}

	private FluvialPreviewCoordinator.ReadyFacts ready(AtomicInteger opened, FakeSource source) {
		FluvialResult result = new FluvialResult() {
			@Override
			public FluvialResultIdentity identity() {
				return new FluvialResultIdentity("hash", "hash", 1L, "input", "settings");
			}

			@Override
			public boolean ownsAnchor(int x, int z) {
				return true;
			}

			@Override
			public FluvialOverlay overlay() {
				return null;
			}

			@Override
			public FluvialBundle bundle() {
				return java.util.List::of;
			}

			@Override
			public void release() {
			}

			@Override
			public PreviewProjection.Frame previewFacts(PreviewProjection.Identity identity, BooleanSupplier current) {
				opened.incrementAndGet();
				source.openedOn.add(Thread.currentThread());
				return source;
			}
		};
		return new FluvialPreviewCoordinator.ReadyFacts(result, IDENTITY);
	}

	/** Tasks run one at a time on a worker thread of the test, in the order they were queued. */
	static final class ManualWorkers implements Executor, AutoCloseable {
		private final ConcurrentLinkedQueue<Runnable> queue = new ConcurrentLinkedQueue<>();
		private final ExecutorService thread = Executors.newSingleThreadExecutor(task -> new Thread(task, "test READY worker"));

		@Override
		public void execute(Runnable task) {
			this.queue.add(task);
		}

		boolean runNext() throws Exception {
			Runnable task = this.queue.poll();
			if (task == null) return false;
			this.thread.submit(task).get(30, TimeUnit.SECONDS);
			return true;
		}

		void runUntil(BooleanSupplier done) throws Exception {
			while (!done.getAsBoolean()) assertTrue(this.runNext(), "the workers ran out of tasks first");
		}

		void runAll() throws Exception {
			while (this.runNext()) {
				// Tasks may queue further tasks.
			}
		}

		@Override
		public void close() {
			this.thread.shutdownNow();
		}
	}

	/** A READY result of tagged values: coarse and exact values differ, and columns from OWNED_BELOW on own no ground. */
	static final class FakeSource implements ReadyPreviewSource, PreviewProjection.Frame {
		final Set<Thread> threads = ConcurrentHashMap.newKeySet();
		final Set<Thread> openedOn = ConcurrentHashMap.newKeySet();
		final AtomicInteger coarseCalls = new AtomicInteger(), exactCalls = new AtomicInteger(), requests = new AtomicInteger();
		final AtomicInteger gridSamples = new AtomicInteger();
		final List<FakeBatch> batches = new CopyOnWriteArrayList<>();
		// Settles each batch in a task of its own after the one that writes it.
		volatile boolean settleLater;
		final ExecutorService tileWorker = Executors.newSingleThreadExecutor(task -> new Thread(task, "test READY tile worker"));
		volatile ReadyPreviewBase.Viewport viewport;
		volatile Consumer<ReadyPreviewBase.TileUpdate> listener;
		volatile CompletableFuture<Void> tiles;
		volatile boolean closed;
		volatile int tileSide = 8;
		Consumer<Runnable> beforeFlow = check -> {};

		@Override
		public FlowLines flowLines(ReadyPreviewBase.Viewport view, Runnable checkCurrent) {
			this.beforeFlow.accept(checkCurrent);
			return null;
		}

		@Override
		public boolean coarse(RenderMode mode, boolean geometry, int x, int z, Probe probe, ReadyPreviewLayers.Point out) {
			this.threads.add(Thread.currentThread());
			this.coarseCalls.incrementAndGet();
			return fill(false, x, z, out);
		}

		/** Writes the tops of every pixel, owned or not, as the source does; a cancelled batch settles as cancelled. */
		@Override
		public Batch coarseGrid(ReadyPreviewBase.Viewport view, int stride, ReadyPreviewBase.CoarseGrid out, Executor workers) {
			var batch = new FakeBatch(stride);
			this.batches.add(batch);
			int columns = Math.ceilDiv(view.columns(), stride), rows = Math.ceilDiv(view.rows(), stride);
			workers.execute(() -> {
				this.threads.add(Thread.currentThread());
				for (int row = 0; row < rows; row++) {
					for (int column = 0; column < columns; column++) {
						if (batch.cancelled) break;
						int x = view.blockX(column * stride), z = view.blockZ(row * stride), index = row * columns + column;
						this.gridSamples.incrementAndGet();
						out.owned()[index] = x < OWNED_BELOW || x >= 1000 && x < 1000 + OWNED_BELOW;
						out.solidTopY()[index] = value(false, x, z);
						out.waterTopY()[index] = value(false, x, z) + 1;
					}
				}
				if (this.settleLater) workers.execute(batch::settle);
				else batch.settle();
			});
			return new Batch(() -> batch.cancelled = true, batch.done.minimalCompletionStage());
		}

		@Override
		public boolean exact(RenderMode mode, int x, int z, Probe probe, ReadyPreviewLayers.Point out) {
			this.threads.add(Thread.currentThread());
			this.exactCalls.incrementAndGet();
			return fill(true, x, z, out);
		}

		private static boolean fill(boolean exact, int x, int z, ReadyPreviewLayers.Point out) {
			out.clear();
			if (x >= OWNED_BELOW && x < 1000 || x >= 1000 + OWNED_BELOW) return false;
			out.color = 0xFF000000 | value(exact, x, z);
			out.solid = value(exact, x, z);
			out.runoff = 1.0F;
			return true;
		}

		@Override
		public CompletableFuture<Void> requestTiles(ReadyPreviewBase.Viewport viewport, Consumer<ReadyPreviewBase.TileUpdate> tileReady) {
			this.requests.incrementAndGet();
			this.viewport = viewport;
			this.listener = tileReady;
			this.tiles = new CompletableFuture<>();
			return this.tiles;
		}

		@Override
		public int exactTileSide() {
			return this.tileSide;
		}

		void deliver(ReadyPreviewBase.TileUpdate tile) throws Exception {
			this.tileWorker.submit(() -> this.listener.accept(tile)).get(30, TimeUnit.SECONDS);
		}

		void finish() throws Exception {
			this.tileWorker.submit(() -> this.tiles.complete(null)).get(30, TimeUnit.SECONDS);
		}

		@Override
		public boolean sample(PreviewProjection.Request request, int x, int z, PreviewProjection.Pixel pixel) {
			return false;
		}

		@Override
		public void close() {
			this.closed = true;
		}
	}

	static final class FakeBatch {
		final int stride;
		final CompletableFuture<Void> done = new CompletableFuture<>();
		volatile boolean cancelled;
		volatile RuntimeException failure;

		FakeBatch(int stride) {
			this.stride = stride;
		}

		void settle() {
			if (this.failure != null) this.done.completeExceptionally(this.failure);
			else if (this.cancelled) this.done.cancel(false);
			else this.done.complete(null);
		}
	}
}
