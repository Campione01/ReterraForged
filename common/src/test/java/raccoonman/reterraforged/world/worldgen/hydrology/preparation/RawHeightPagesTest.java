package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.SplittableRandom;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.WorkspacePlan.LeaseEvent;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.WorkspacePlan.PartEvent;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.WorkspacePlan.WorkKey;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.WorkspacePlan.WorkState;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChangeSet;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.EpochKey;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SurfaceView;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SurfaceView.Layer;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SurfaceView.Unit;

class RawHeightPagesTest {
	static ChangeSet.Revision revision(int epoch, int scale) {
		var terrain = new ChangeSet.Terrain(42, "overworld", "terrain", "registry", "coast", "sampler",
			Double.doubleToRawLongBits(scale));
		var identity = new ChangeSet.Identity(ChangeSet.Arm.A0, terrain, "island", "settings", 1, 1, 1, 1);
		return new ChangeSet.Revision(identity, new EpochKey("domain", 30, epoch), epoch, 0, epoch, 0, 0, 0, 0);
	}

	static SurfaceView.Key key(ChangeSet.Lease lease, Layer layer, Unit unit) {
		var context = new SurfaceView.Context(SurfaceView.Stage.FINAL, "pages", "overlay", "filter", "layout",
			1, "hybrid", 1, 0, 0);
		return new SurfaceView.Key(lease.revision(), layer, unit, context, 1);
	}

	static final class Pool implements AutoCloseable {
		final ChangeSet.Lease epoch = new ChangeSet.Lease(revision(0, 96));
		final WorkKey work = new WorkKey("f", 1, this.epoch.revision().identity(), "pages", 1, false);
		final WorkState done = new WorkState(this.work, 0, 5, false, true);
		final ArrayList<PartEvent> events = new ArrayList<>();
		final RawHeightPages.Capacity grant;
		final RawHeightPages pages;
		final RawHeightPages.Access raw;

		Pool(int slots, int history, TerrainScratch scratch) { this(slots, history, scratch, 544, 1); }

		Pool(int slots, int history, TerrainScratch scratch, long disk, int directory) {
			this.grant = new RawHeightPages.Capacity(slots, Math.max(16, slots / 16), Math.max(0, history),
				scratch == null ? 0 : disk, directory);
			this.pages = new RawHeightPages(this.work, 1, this.grant, scratch, history >= 0, this.events::add);
			this.raw = this.pages.bind(this.epoch, key(this.epoch, Layer.RAW, Unit.NORMALIZED_FLOAT));
		}

		PreparationMetrics.WorkSample sample(String phase) {
			var timing = new PreparationMetrics.Timing(1, 1, -1, -1, -1, -1);
			return new PreparationMetrics.WorkSample(this.work, phase, 1, phase, "raw", 0, timing, false, null);
		}

		@Override public void close() {
			this.epoch.close();
			this.pages.release(this.done);
		}
	}

	@Test void separatesLayersAndDemandFromSuccessfulDeliveryAtNegativeCoordinates() {
		int x = -257, z = -32;
		long address = RawHeightKey.address(x, z);
		assertEquals(-288, RawHeightKey.bounds(address).x0());
		assertEquals(31, RawHeightKey.index(x, z));
		assertTrue(address < RawHeightKey.address(0, z));
		try (var pool = new Pool(5, 1, null)) {
			var raw = pool.raw.source;
			var base = key(pool.epoch, Layer.PUBLICATION_BASE, Unit.BLOCKS_DOUBLE);
			var retry = new SurfaceView.Key(base.revision(), base.layer(), base.unit(), base.context(), 2);
			var plan = new HeightRetentionPlan(3);
			assertThrows(IllegalStateException.class, () -> plan.wants(raw, x, z));
			assertThrows(IllegalArgumentException.class, () -> plan.requireRaw(retry, x, z));
			assertTrue(plan.requireRaw(raw, x, z));
			assertTrue(plan.requirePublicationBase(retry, x, z));
			assertTrue(plan.requirePublicationBase(base, x, z));
			assertTrue(plan.requirePublicationBase(retry, x, z));
			assertFalse(plan.requireRaw(raw, 0, 0));
			assertEquals(512 + 3 * 384, plan.freeze().retainedBytes());
			assertThrows(IllegalStateException.class, () -> plan.requirePublicationBase(retry, x, z));
			long ocean = Double.doubleToRawLongBits(-123.00000000000001);
			var bounds = RawHeightKey.bounds(address);
			var output = new SurfaceView(pool.epoch, retry, bounds, (a, b) -> 0x80000000L);
			var publication = new SurfaceView(pool.epoch, base, bounds, (a, b) -> ocean);
			try (var r = pool.raw.pin(address);
			     var f = pool.pages.bind(pool.epoch, retry).pin(address);
			     var b = pool.pages.bind(pool.epoch, base).pin(address)) {
				var view = r.view(x, z);
				assertFalse(view.valid(view.key(), x, z));
				assertThrows(CancellationException.class, () -> r.raw(x, z, false, (i, j) -> { throw new CancellationException(); }));
				assertFalse(view.valid(view.key(), x, z));
				assertThrows(IllegalStateException.class, () -> r.retain(plan, output, x, z));
				assertThrows(IllegalStateException.class, () -> f.raw(x, z, true, (i, j) -> 1));
				assertThrows(IllegalStateException.class, () -> b.retain(plan, output, x, z));
				var narrow = new RawHeightPages.Resident(RawHeightKey.of(raw, address), 1, new int[RawHeightKey.COLUMNS], null);
				assertThrows(IllegalArgumentException.class, () -> narrow.publish(RawHeightKey.index(x, z), ocean, false));
				assertFalse(f.retain(plan, output, x - 1, z));
				assertTrue(f.retain(plan, output, x, z));
				assertFalse(f.retain(plan, output, x, z));
				assertTrue(b.retain(plan, publication, x, z));
				r.raw(x, z, false, (i, j) -> Float.intBitsToFloat(0x7fc12345));
				assertEquals(0x7fc12345L, view.bitsAt(view.key(), x, z));
				assertEquals(0x80000000L, f.view(x, z).bitsAt(f.view(x, z).key(), x, z));
				assertEquals(ocean, b.view(x, z).bitsAt(b.view(x, z).key(), x, z));
				assertTrue(pool.pages.retainedBytes() <= pool.grant.heapBytes(true));
			}
			var split = pool.pages.drain(pool.sample("sample"), null, null);
			assertEquals(3, split.volumes().rawRequests());
			assertEquals(1, split.costs().rawAlreadyPresent());
			assertEquals(1, split.costs().rawNewlyEvaluated());
			assertEquals(0, split.costs().rawRecomputed());
		}
	}

	@Test void pinsWholeBatchesAndRejectsStaleViewsEvenWhenAnAddressReturns() {
		long left = RawHeightKey.address(-1, -1), right = RawHeightKey.address(0, -1);
		long other = RawHeightKey.address(32, 0);
		try (var pool = new Pool(2, 3, null)) {
			SurfaceView view;
			SurfaceView.Key old;
			try (var both = pool.raw.pin(right, left, left)) {
				view = both.view(-1, -1);
				old = view.key();
				both.raw(-1, -1, true, (a, b) -> -0.0f);
				both.raw(0, -1, true, (a, b) -> 2);
				assertThrows(IndexOutOfBoundsException.class, () -> both.view(32, 0));
				assertNull(pool.raw.pin(left, other));
				assertThrows(IllegalStateException.class, () -> pool.pages.release(pool.done));
				assertThrows(IllegalStateException.class, () -> pool.pages.handoff("busy", revision(1, 96)));
				assertEquals(3, pool.raw.raw(32, 0, true, (a, b) -> 3));
				assertEquals(0x80000000L, view.bitsAt(old, -1, -1));
			}
			assertThrows(IllegalStateException.class, () -> view.bitsAt(old, -1, -1));
			pool.raw.raw(32, 0, true, (a, b) -> 3);
			try (var back = pool.raw.pin(left)) {
				var fresh = back.view(-1, -1);
				assertThrows(IllegalStateException.class, () -> fresh.valid(old, -1, -1));
				assertFalse(fresh.valid(fresh.key(), -1, -1));
				assertEquals(0x80000000, Float.floatToRawIntBits(back.raw(-1, -1, true, (a, b) -> -0.0f)));
			}
			assertEquals(2, pool.pages.drain(pool.sample("pins"), null, null).costs().rawRecomputed());
		}
	}

	@Test void theAmpleFileKeepsWhatTheLeastOneLosesAndTheHeapPaysNoMore(@TempDir Path dir) {
		var empty = new TerrainScratch(dir, ArtifactFingerprint.hashUtf8("ample"), ignored -> 48L << 30);
		var narrow = new TerrainScratch(dir, ArtifactFingerprint.hashUtf8("ample"), ignored -> 9L << 30);
		for (var scratch : new TerrainScratch[] { empty, narrow }) {
			var capacity = new RawHeightPages.Capacity(1, 4, 16, 544, 64 * 544, 1);
			assertEquals(new RawHeightPages.Capacity(1, 4, 16, 544, 1).heapBytes(true), capacity.heapBytes(true));
			capacity = new RawHeightPages.Capacity(1, 4, 16, 544, 64 * 544, 64);
			try (var epoch = new ChangeSet.Lease(revision(0, 96))) {
				var work = new WorkKey("f", 1, epoch.revision().identity(), "pages", 1, false);
				var pages = new RawHeightPages(work, 1, capacity, scratch, true, null);
				var raw = pages.bind(epoch, key(epoch, Layer.RAW, Unit.NORMALIZED_FLOAT));
				int[] evaluated = {0};
				RawHeightPages.Evaluator exact = (x, z) -> {
					evaluated[0]++;
					return Float.intBitsToFloat(0x7fc00001 + x);
				};
				for (int turn = 0; turn < 3; turn++) {
					for (int page = 0; page < 12; page++) assertEquals(0x7fc00001 + 32 * page, Float.floatToRawIntBits(raw.raw(32 * page, 0, true, exact)));
				}
				assertEquals(scratch == empty ? 12 : 36, evaluated[0]);
				assertEquals(scratch == empty ? 64 * 544 : 544, pages.external().reservedBytes());
				pages.release(new WorkState(work, 0, 5, false, true));
			}
		}
	}

	@Test void diskHitPrecedesDisplacementAndOnlyRealRetirementCounts(@TempDir Path dir) {
		var scratch = new TerrainScratch(dir, ArtifactFingerprint.hashUtf8("rotate"), ignored -> 32L << 30);
		try (var pool = new Pool(1, 3, scratch)) {
			RawHeightPages.Evaluator exact = (x, z) -> Float.intBitsToFloat(0x7fc00001 + x);
			pool.raw.raw(0, 0, false, exact);
			pool.raw.raw(32, 0, false, exact);
			float hit = pool.raw.raw(0, 0, true, (x, z) -> fail("disk hit replaced"));
			assertEquals(0x7fc00001, Float.floatToRawIntBits(hit));
			var first = pool.pages.drain(pool.sample("before"), null, null);
			assertEquals(1, first.costs().rawAlreadyPresent());
			assertEquals(2, first.costs().rawNewlyEvaluated());
			assertEquals(0, first.volumes().retiredPages());
			pool.raw.raw(64, 0, true, exact);
			assertEquals(0x7fc00021, Float.floatToRawIntBits(pool.raw.raw(32, 0, true, exact)));
			var io = pool.pages.external();
			assertEquals(544, io.highWater());
			assertEquals(544, io.readBytes());
			assertEquals(4 * 544, io.writtenBytes());
			assertEquals(3, io.wraps());
			var last = pool.pages.drain(pool.sample("after"), null, null);
			assertEquals(2, last.volumes().rawRequests());
			assertEquals(1, last.costs().rawNewlyEvaluated());
			assertEquals(1, last.costs().rawRecomputed());
			assertEquals(2, last.volumes().retiredPages());
			assertEquals(1, last.costs().evictedBeforeUse());
			assertEquals(0, last.costs().rawAlreadyPresent());
		}
	}

	@Test void parkedPagesComeBackWithEveryColumn(@TempDir Path dir) throws Exception {
		var scratch = new TerrainScratch(dir, ArtifactFingerprint.hashUtf8("park"), ignored -> 32L << 30);
		RawHeightPages.Evaluator exact = (x, z) -> Float.intBitsToFloat(0x7fc00001 + 100 * z + x);
		RawHeightPages.Evaluator none = (x, z) -> fail("evaluated again");
		try (var pool = new Pool(4, 8, scratch)) {
			var reader = pool.raw.reader();
			reader.raw(0, 0, false, exact);
			for (int z = 0; z < 4; z++) for (int x = 32; x < 64; x++) pool.raw.raw(x, z, true, exact);
			reader.raw(64, 0, true, exact);
			long before = pool.pages.retainedBytes();
			assertEquals(3, pool.pages.park(() -> {}));
			assertEquals(before - 3 * 5120 + HeightPageRing.capacityBytes(pool.grant.parkingBytes(), 4), pool.pages.retainedBytes());
			assertEquals(2, files(dir));
			assertEquals(0, pool.pages.park(() -> {}), "nothing is resident");
			assertEquals(0x7fc00001, Float.floatToRawIntBits(reader.raw(0, 0, true, none)));
			for (int z = 0; z < 4; z++) for (int x = 32; x < 64; x++) {
				assertEquals(0x7fc00001 + 100 * z + x, Float.floatToRawIntBits(pool.raw.raw(x, z, true, none)));
			}
			reader.raw(1, 0, true, exact);
			assertEquals(0x7fc00041, Float.floatToRawIntBits(reader.raw(64, 0, true, none)));
			assertEquals(before, pool.pages.retainedBytes());
			assertEquals(1, files(dir), "the last page closes its file");
			var split = pool.pages.drain(pool.sample("park"), null, null);
			assertEquals(131, split.costs().rawNewlyEvaluated());
			assertEquals(0, split.costs().rawRecomputed());
			assertEquals(0, split.volumes().retiredPages());
		}
	}

	@Test void aRefusedOrCancelledParkingLeavesThePoolAsItWas(@TempDir Path dir) throws Exception {
		var asked = new AtomicInteger();
		// The ring opens, the parking file opens, its first write finds the disk full.
		var scratch = new TerrainScratch(dir, ArtifactFingerprint.hashUtf8("full"), ignored -> asked.incrementAndGet() == 3 ? 0 : 32L << 30);
		RawHeightPages.Evaluator exact = (x, z) -> x, none = (x, z) -> fail("evaluated again");
		try (var pool = new Pool(4, 8, scratch)) {
			pool.raw.raw(0, 0, true, exact);
			pool.raw.raw(32, 0, false, exact);
			long before = pool.pages.retainedBytes();
			assertEquals(0, pool.pages.park(() -> {}));
			assertEquals(3, asked.get());
			var cancelled = new CancellationException();
			assertSame(cancelled, assertThrows(CancellationException.class, () -> pool.pages.park(() -> { throw cancelled; })));
			try (var held = pool.raw.pin(RawHeightKey.address(0, 0))) {
				assertEquals(0, pool.pages.park(() -> {}), "a page is pinned");
			}
			assertEquals(before, pool.pages.retainedBytes());
			assertEquals(1, files(dir));
			assertEquals(1, pool.raw.raw(1, 0, true, exact));
			assertEquals(1, pool.raw.raw(1, 0, true, none), "the page still takes columns");
			assertEquals(32, pool.raw.raw(32, 0, true, none));
			assertEquals(0, pool.pages.drain(pool.sample("full"), null, null).volumes().retiredPages());
		}
	}

	@Test void aPoolThatGivesUpKeepsEveryValueAndNoPage(@TempDir Path dir) throws Exception {
		var scratch = new TerrainScratch(dir, ArtifactFingerprint.hashUtf8("give-up"), ignored -> 32L << 30);
		var pool = new Pool(4, 8, scratch, 1 << 20, 64);
		try (pool) {
			var reader = pool.raw.reader();
			for (int page = 0; page < 6; page++) page(pool, page, RawHeightPagesTest::height);
			assertHeight(160, 0, reader.raw(160, 0, true, RawHeightPagesTest::none));
			long before = pool.pages.retainedBytes(), left;
			try (var held = pool.raw.pin(RawHeightKey.address(160, 0))) {
				left = pool.pages.giveUp();
				assertTrue(left < before - 3 * 5120, () -> before + " " + pool.pages.retainedBytes());
				assertTrue(pool.pages.retainedBytes() <= left);
				assertEquals(0, files(dir));
				assertNull(pool.raw.pin(RawHeightKey.address(0, 0)), "no page is lent again");
				assertHeight(160, 0, held.raw(160, 0, true, RawHeightPagesTest::none));
				assertHeight(191, 31, held.raw(191, 31, true, RawHeightPagesTest::height));
			}
			assertEquals(left, pool.pages.giveUp(), "there is nothing more to give");
			for (int page = 0; page < 6; page++) page(pool, page, RawHeightPagesTest::height);
			assertHeight(160, 0, reader.raw(160, 0, true, RawHeightPagesTest::height));
			assertEquals(0, pool.pages.park(() -> {}));
			var split = pool.pages.drain(pool.sample("give-up"), null, null);
			assertEquals(6 * DENSE + 1, split.costs().rawNewlyEvaluated());
			assertEquals(6 * DENSE + 1, split.costs().rawRecomputed());
			assertEquals(6, split.volumes().retiredPages());
		}
		assertEquals(0, pool.pages.retainedBytes());
	}

	/** Pages are on their way to the file and back while the pool ends. */
	@Test @Timeout(120) void readersGoOnWhileThePoolGivesUp(@TempDir Path dir) throws Exception {
		var scratch = new TerrainScratch(dir, ArtifactFingerprint.hashUtf8("race"), ignored -> 32L << 30);
		for (int round = 0; round < 20; round++) {
			var threads = new ArrayList<Thread>();
			var reads = new ArrayList<FutureTask<Void>>();
			var pool = new Pool(8, -1, scratch, 1 << 20, 256);
			try (pool) {
				var warm = new CountDownLatch(400);
				for (int lane = 0; lane < 4; lane++) {
					var random = new SplittableRandom(4 * round + lane);
					reads.add(start(threads, () -> {
						for (int i = 0; i < 1000; i++) {
							int x = random.nextInt(-1024, 1024), z = random.nextInt(64);
							assertHeight(x, z, pool.raw.raw(x, z, true, RawHeightPagesTest::height));
							warm.countDown();
						}
						return null;
					}));
				}
				warm.await();
				long left = pool.pages.giveUp();
				for (var read : reads) read.get();
				assertTrue(pool.pages.retainedBytes() <= left);
				assertEquals(0, files(dir));
			}
			assertEquals(0, pool.pages.retainedBytes());
		}
	}

	/** More than 96 columns, so that the page takes 4,352 bytes in the file. */
	private static final int DENSE = 97;

	private static float height(int x, int z) { return Float.intBitsToFloat(0x7fc00000 | (31 * x + z & 0x3fffff)); }

	private static float none(int x, int z) { return fail("evaluated again: " + x + ", " + z); }

	private static void assertHeight(int x, int z, float value) {
		assertEquals(Float.floatToRawIntBits(height(x, z)), Float.floatToRawIntBits(value), () -> x + ", " + z);
	}

	private static void page(Pool pool, int page, RawHeightPages.Evaluator exact) {
		for (int i = 0; i < DENSE; i++) {
			int x = 32 * page + i % 32, z = i / 32;
			assertHeight(x, z, pool.raw.raw(x, z, true, exact));
		}
	}

	private static FutureTask<Void> start(ArrayList<Thread> threads, Callable<Void> work) {
		var task = new FutureTask<>(work);
		var thread = new Thread(task, "height-pages-" + threads.size());
		thread.setDaemon(true);
		threads.add(thread);
		thread.start();
		return task;
	}

	/** The ring opens, its first page asks for a MiB. The third question comes from a thread that has just written and
	 * asks for the next MiB: it holds the file as long as the disk does not answer. */
	private static TerrainScratch slowDisk(Path dir, CountDownLatch busy, CountDownLatch go) {
		var asked = new AtomicInteger();
		return new TerrainScratch(dir, ArtifactFingerprint.hashUtf8("busy"), ignored -> {
			if (asked.incrementAndGet() == 3) {
				busy.countDown();
				try {
					go.await();
				} catch (InterruptedException stopped) {
					throw new CancellationException();
				}
			}
			return 32L << 30;
		});
	}

	@Test @Timeout(120) void aBusyFileHoldsUpNobodyWhoDoesNotNeedIt(@TempDir Path dir) throws Exception {
		int resident = 2044, evicted = 121, pages = resident + evicted;
		var busy = new CountDownLatch(1);
		var go = new CountDownLatch(1);
		var scratch = slowDisk(dir, busy, go);
		var threads = new ArrayList<Thread>();
		try (var pool = new Pool(2048, 4096, scratch, 16 << 20, 4096)) {
			var writer = start(threads, () -> {
				for (int i = 0; i < pages; i++) page(pool, i, RawHeightPagesTest::height);
				return null;
			});
			busy.await();
			assertEquals(evicted * 4352, pool.pages.external().writtenBytes());

			page(pool, resident, RawHeightPagesTest::none);
			// This request pushes out the oldest page. It comes back from memory.
			assertHeight(32 * pages, 0, pool.raw.raw(32 * pages, 0, true, RawHeightPagesTest::height));
			page(pool, evicted, RawHeightPagesTest::none);
			assertEquals(0, pool.pages.external().readBytes());

			// Page 0 is in the file. One thread waits for the file, another one for the page, nobody for the pool.
			var first = start(threads, () -> { page(pool, 0, RawHeightPagesTest::none); return null; });
			while (threads.get(1).getState() != Thread.State.WAITING) Thread.onSpinWait();
			var second = start(threads, () -> { page(pool, 0, RawHeightPagesTest::none); return null; });
			while (threads.get(2).getState() != Thread.State.WAITING) Thread.onSpinWait();
			page(pool, resident, RawHeightPagesTest::none);
			assertThrows(IllegalStateException.class, () -> pool.pages.release(pool.done), "a transfer runs");
			assertFalse(first.isDone() || second.isDone() || writer.isDone());

			go.countDown();
			writer.get();
			first.get();
			second.get();
			assertEquals(4352, pool.pages.external().readBytes(), "one transfer for both");
			for (int i = 0; i < pages; i++) page(pool, i, RawHeightPagesTest::none);
			var split = pool.pages.drain(pool.sample("busy"), null, null);
			assertEquals(DENSE * pages + 1, split.costs().rawNewlyEvaluated());
			assertEquals(0, split.costs().rawRecomputed());
			assertEquals(0, split.volumes().retiredPages());
		}
		assertEquals(0, files(dir));
	}

	@Test @Timeout(60) void aWaitingReaderGoesOnAloneAndKeepsItsInterrupt(@TempDir Path dir) throws Exception {
		var busy = new CountDownLatch(1);
		var go = new CountDownLatch(1);
		var threads = new ArrayList<Thread>();
		try (var pool = new Pool(2048, 4096, slowDisk(dir, busy, go), 16 << 20, 4096)) {
			var writer = start(threads, () -> {
				for (int i = 0; i < 2044 + 121; i++) page(pool, i, RawHeightPagesTest::height);
				return null;
			});
			busy.await();
			// The first thread waits for the file, the second one for its page. Both are interrupted.
			var first = start(threads, () -> {
				assertThrows(CancellationException.class, () -> pool.raw.raw(0, 0, true, RawHeightPagesTest::none));
				return null;
			});
			while (threads.get(1).getState() != Thread.State.WAITING) Thread.onSpinWait();
			var second = start(threads, () -> {
				assertHeight(0, 0, pool.raw.raw(0, 0, true, RawHeightPagesTest::height));
				assertTrue(Thread.interrupted(), "the interrupt is still there");
				return null;
			});
			while (threads.get(2).getState() != Thread.State.WAITING) Thread.onSpinWait();
			threads.get(1).interrupt();
			threads.get(2).interrupt();
			go.countDown();
			first.get();
			second.get();
			writer.get();
		}
	}

	@Test @Timeout(120) void aRingWithRoomForAllLosesNoPage(@TempDir Path dir) throws Exception {
		var scratch = new TerrainScratch(dir, ArtifactFingerprint.hashUtf8("room"), ignored -> 32L << 30);
		var threads = new ArrayList<Thread>();
		int pages = 8000;
		// Four blocks of two pages, 4,088 pages in memory, and a file that never goes round.
		try (var pool = new Pool(4096, 8192, scratch, 20_000 * 4352, 20_000)) {
			var tasks = new ArrayList<FutureTask<Void>>();
			for (int id = 0; id < 16; id++) {
				int first = id;
				tasks.add(start(threads, () -> {
					for (int i = first; i < pages; i += 16) page(pool, i, RawHeightPagesTest::height);
					return null;
				}));
			}
			for (var task : tasks) task.get();
			tasks.clear();
			for (int id = 0; id < 16; id++) {
				// Two threads each ask for the same pages, one of them by columns, the other one by runs.
				var random = new SplittableRandom(id / 2);
				boolean runs = id % 2 == 1;
				tasks.add(start(threads, () -> {
					var run = new RawHeightPages.RawBatch(DENSE) {
						@Override void evaluateMissing(int count) { fail("evaluated again"); }
					};
					for (int i = 0; i < 1500; i++) {
						int page = random.nextInt(pages), column = random.nextInt(DENSE), x = 32 * page + column % 32, z = column / 32;
						if (!runs) {
							assertHeight(x, z, pool.raw.raw(x, z, true, RawHeightPagesTest::none));
							continue;
						}
						for (int c = 0; c < DENSE; c++) {
							run.x[c] = 32 * page + c % 32;
							run.z[c] = c / 32;
						}
						pool.raw.rawBatch(run, DENSE, true);
						for (int c = 0; c < DENSE; c++) assertHeight(run.x[c], run.z[c], run.values[c]);
					}
					return null;
				}));
			}
			for (var task : tasks) task.get();
			assertTrue(pool.pages.external().readBytes() > 0);
			assertEquals(0, pool.pages.external().wraps());
			var split = pool.pages.drain(pool.sample("room"), null, null);
			assertEquals(DENSE * pages, split.costs().rawNewlyEvaluated());
			assertEquals(0, split.costs().rawRecomputed());
			assertEquals(0, split.volumes().retiredPages());
		}
	}

	@ParameterizedTest
	@ValueSource(booleans = {false, true})
	@Timeout(60) void anInterruptedTransferLeavesNoPinAndNoHalfPage(boolean reading, @TempDir Path dir) throws Exception {
		var scratch = new TerrainScratch(dir, ArtifactFingerprint.hashUtf8("stop"), ignored -> 32L << 30);
		try (var pool = new Pool(2, 8, scratch, 16 * 4352, 16)) {
			for (int i = 0; i < 3; i++) page(pool, i, RawHeightPagesTest::height);
			assertEquals(4352, pool.pages.external().writtenBytes());
			Thread.currentThread().interrupt();
			assertThrows(CancellationException.class,
				() -> pool.raw.raw(reading ? 0 : 96, 0, true, RawHeightPagesTest::none));
			assertTrue(Thread.interrupted());
			assertEquals(0, files(dir), "the interrupt closed the file");
			page(pool, 2, RawHeightPagesTest::none);
			for (int i : new int[] {0, 1, 3}) page(pool, i, RawHeightPagesTest::height);
			// Page 1 was on its way out. It is lost with page 0, both are computed again.
			assertEquals(2 * DENSE, pool.pages.drain(pool.sample("stop"), null, null).costs().rawRecomputed());
		}
	}

	@Test @Timeout(60) void aFullDiskKeepsWhatItHasAndTheRestIsComputedAgain(@TempDir Path dir) throws Exception {
		var asked = new AtomicInteger();
		var scratch = new TerrainScratch(dir, ArtifactFingerprint.hashUtf8("little"), ignored -> asked.incrementAndGet() > 2 ? 0 : 32L << 30);
		int written = (1 << 20) / 4352, pages = written + 20;
		try (var pool = new Pool(2, 512, scratch, 4 << 20, 1024)) {
			for (int i = 0; i < pages; i++) page(pool, i, RawHeightPagesTest::height);
			assertEquals(written * 4352, pool.pages.external().writtenBytes());
			for (int i = 0; i < written; i++) page(pool, i, RawHeightPagesTest::none);
			for (int i = written; i < pages; i++) page(pool, i, RawHeightPagesTest::height);
			var split = pool.pages.drain(pool.sample("little"), null, null);
			assertEquals(20 * DENSE, split.costs().rawRecomputed());
			assertEquals(pages + 18, split.volumes().retiredPages());
		}
	}

	@ParameterizedTest
	@ValueSource(ints = {1, 16})
	@Timeout(120) void everyReaderGetsTheSameBitsWhilePagesComeAndGo(int readers, @TempDir Path dir) throws Exception {
		var scratch = new TerrainScratch(dir, ArtifactFingerprint.hashUtf8("many"), ignored -> 32L << 30);
		var threads = new ArrayList<Thread>();
		// 1,022 pages in memory, two on their way, 200 in the file, for 1,500 pages.
		try (var pool = new Pool(1024, 2048, scratch, 200 * 4352, 1024)) {
			for (int i = 0; i < 1500; i++) if (i % 3 != 0) page(pool, i, RawHeightPagesTest::height);
			var tasks = new ArrayList<FutureTask<Void>>();
			for (int id = 0; id < readers; id++) {
				var random = new SplittableRandom(id);
				tasks.add(start(threads, () -> {
					var reader = pool.raw.reader();
					for (int i = 0; i < 48_000 / readers; i++) {
						int x = 32 * random.nextInt(1500) + random.nextInt(32), z = random.nextInt(32);
						switch (random.nextInt(3)) {
							case 0 -> assertHeight(x, z, reader.raw(x, z, true, RawHeightPagesTest::height));
							case 1 -> assertHeight(x, z, pool.raw.raw(x, z, true, RawHeightPagesTest::height));
							default -> {
								try (var pair = pool.raw.pin(RawHeightKey.address(x, z), RawHeightKey.address(x + 32, z))) {
									assertHeight(x + 32, z, pair.raw(x + 32, z, true, RawHeightPagesTest::height));
									assertHeight(x, z, pair.raw(x, z, true, RawHeightPagesTest::height));
								}
							}
						}
					}
					return null;
				}));
			}
			for (var task : tasks) task.get();
			var io = pool.pages.external();
			assertTrue(io.wraps() > 1 && io.readBytes() > 0, io::toString);
			assertTrue(pool.pages.retainedBytes() <= pool.grant.heapBytes(true));
		}
		assertEquals(0, files(dir));
	}

	@Test @Timeout(60) void manyReadersEmptyTheParkedFile(@TempDir Path dir) throws Exception {
		var scratch = new TerrainScratch(dir, ArtifactFingerprint.hashUtf8("crowd"), ignored -> 32L << 30);
		var threads = new ArrayList<Thread>();
		try (var pool = new Pool(64, 64, scratch, 64 * 4352, 64)) {
			for (int i = 0; i < 64; i++) page(pool, i, RawHeightPagesTest::height);
			assertEquals(64, pool.pages.park(() -> {}));
			page(pool, 0, RawHeightPagesTest::none);
			assertEquals(1, pool.pages.park(() -> {}), "beside the pages still parked");
			assertEquals(2, files(dir));
			var tasks = new ArrayList<FutureTask<Void>>();
			for (int id = 0; id < 8; id++) {
				tasks.add(start(threads, () -> {
					for (int i = 0; i < 64; i++) page(pool, i, RawHeightPagesTest::none);
					return null;
				}));
			}
			for (var task : tasks) task.get();
			assertEquals(1, files(dir), "the last page closes its file");
			assertEquals(0, pool.pages.drain(pool.sample("crowd"), null, null).volumes().retiredPages());
		}
	}

	private static long files(Path dir) throws Exception {
		try (var found = java.nio.file.Files.walk(dir)) {
			return found.filter(file -> file.toString().endsWith(".frames")).count();
		}
	}

	@Test void sameSourceHandoffReusesOnlyRawAndChargesOnePhysicalOwner() {
		var pool = new Pool(3, 1, null);
		try (pool; var next = new ChangeSet.Lease(revision(1, 96)); var wrong = new ChangeSet.Lease(revision(1, 64))) {
			assertThrows(IllegalArgumentException.class, () -> pool.pages.bind(wrong, key(wrong, Layer.RAW, Unit.NORMALIZED_FLOAT)));
			assertThrows(IllegalArgumentException.class, () -> pool.pages.bind(pool.epoch, key(pool.epoch, Layer.ROUTING, Unit.BLOCKS_FLOAT)));
			pool.raw.raw(3, 4, false, (a, b) -> -1);
			var base = key(pool.epoch, Layer.PUBLICATION_BASE, Unit.BLOCKS_DOUBLE);
			var plan = new HeightRetentionPlan(1);
			plan.requirePublicationBase(base, 3, 4);
			long address = RawHeightKey.address(3, 4);
			try (var page = pool.pages.bind(pool.epoch, base).pin(address)) {
				assertTrue(page.retain(plan.freeze(), new SurfaceView(pool.epoch, base,
					RawHeightKey.bounds(address), (x, z) -> 1), 3, 4));
			}
			assertThrows(IllegalStateException.class, () -> pool.pages.bind(next, key(next, Layer.RAW, Unit.NORMALIZED_FLOAT)));
			pool.pages.handoff("NEXT", next.revision());
			assertThrows(IllegalStateException.class, () -> pool.pages.handoff("STALE", pool.epoch.revision()));
			assertThrows(IllegalStateException.class, () -> pool.raw.pin(address));
			var access = pool.pages.bind(next, key(next, Layer.RAW, Unit.NORMALIZED_FLOAT));
			assertEquals(-1, access.raw(3, 4, true, (a, b) -> fail("same recipe")));
			try (var fresh = pool.pages.bind(next, key(next, Layer.PUBLICATION_BASE, Unit.BLOCKS_DOUBLE)).pin(address)) {
				var view = fresh.view(3, 4);
				assertFalse(view.valid(view.key(), 3, 4));
			}
			assertThrows(IllegalStateException.class, () -> pool.pages.release(new WorkState(pool.work, 1, 5, true, false)));
		}
		assertEquals(0, pool.pages.retainedBytes());
		assertEquals(java.util.List.of(LeaseEvent.GRANT, LeaseEvent.ALLOCATE, LeaseEvent.HANDOFF,
			LeaseEvent.RETIRE, LeaseEvent.RELEASE), pool.events.stream().map(PartEvent::event).toList());
		assertTrue(pool.events.stream().allMatch(e -> e.part().key().equals(pool.work)));
		assertEquals(0, pool.events.getLast().part().capacityBytes());
	}

	@Test void historyIsOptionalAndNeverGrantsARead() {
		assertThrows(IllegalArgumentException.class, () -> new RawHeightPages.Capacity(0, 1, 1, 0, 0));
		try (var pool = new Pool(1, 0, null); var off = new Pool(1, -1, null)) {
			pool.raw.raw(0, 0, true, (x, z) -> 2);
			var lost = pool.pages.drain(pool.sample("lost"), null, null);
			assertTrue(lost.incompleteHistory());
			assertEquals(-1, lost.costs().rawNewlyEvaluated());
			assertEquals(-1, lost.costs().rawRecomputed());
			assertEquals(0, lost.volumes().historyBytes());
			assertEquals(2, pool.raw.raw(0, 0, true, (x, z) -> fail("still a hit")));
			assertEquals(2, off.raw.raw(0, 0, true, (x, z) -> 2));
			assertThrows(IllegalStateException.class, () -> off.pages.drain(off.sample("off"), null, null));
			assertEquals(pool.pages.retainedBytes(), off.pages.retainedBytes());
		}
	}

	@Test void aReaderWithoutPinsNeverSeesAPageThatLeftThePool() {
		try (var pool = new Pool(2, 5, null); var next = new ChangeSet.Lease(revision(1, 96))) {
			RawHeightPages.Evaluator exact = (x, z) -> x + 1000 * z;
			RawHeightPages.Evaluator none = (x, z) -> fail("evaluated again");
			var reader = pool.raw.reader();
			assertEquals(0, reader.raw(0, 0, true, exact));
			assertEquals(1, reader.raw(1, 0, true, exact));
			assertEquals(1, reader.raw(1, 0, true, none));
			assertEquals(1, pool.raw.raw(1, 0, true, none), "the reader publishes what it computes");
			var before = pool.pages.drain(pool.sample("near"), null, null).costs();
			assertEquals(2, before.rawNewlyEvaluated());
			assertEquals(2, before.rawAlreadyPresent());
			// Two other pages take both slots, and with them the arrays of the page the reader remembers.
			pool.raw.raw(32, 0, true, exact);
			pool.raw.raw(64, 0, true, exact);
			assertEquals(1, reader.raw(1, 0, true, exact));
			// The page leaves while the reader computes one of its columns. Its arrays then hold the same place of another page.
			assertEquals(2, reader.raw(2, 0, true, (x, z) -> {
				pool.raw.raw(32, 0, true, exact);
				pool.raw.raw(66, 0, true, exact);
				return exact.evaluate(x, z);
			}));
			assertEquals(66, pool.raw.raw(66, 0, true, none), "a late column stays out of the new page");
			assertEquals(2, reader.raw(2, 0, true, exact));
			var after = pool.pages.drain(pool.sample("far"), null, null).costs();
			assertEquals(4, after.rawNewlyEvaluated());
			assertEquals(3, after.rawRecomputed());
			assertEquals(1, after.rawAlreadyPresent());
			pool.pages.handoff("NEXT", next.revision());
			assertThrows(IllegalStateException.class, () -> reader.raw(2, 0, true, none), "known column");
			var fresh = pool.pages.bind(next, key(next, Layer.RAW, Unit.NORMALIZED_FLOAT)).reader();
			assertEquals(2, fresh.raw(2, 0, true, none));
			next.close();
			assertThrows(IllegalStateException.class, () -> fresh.raw(2, 0, true, none), "known column");
			assertThrows(IllegalStateException.class, () -> fresh.raw(3, 0, true, none), "missing column");
		}
	}

	@Test void oneSuccessfulFillForConcurrentReaders() throws Exception {
		try (var pool = new Pool(1, 1, null); var batch = pool.raw.pin(RawHeightKey.address(1, 1))) {
			var start = new CountDownLatch(1);
			var evaluations = new AtomicInteger();
			RawHeightPages.Evaluator exact = (x, z) -> evaluations.incrementAndGet();
			var waiter = new FutureTask<>(() -> {
				start.await();
				return batch.raw(1, 1, true, exact);
			});
			Thread worker = new Thread(waiter, "height-page-reader");
			worker.start();
			start.countDown();
			assertEquals(1, batch.raw(1, 1, true, exact));
			assertEquals(1, waiter.get().floatValue());
			worker.join();
			assertEquals(1, evaluations.get());
		}
	}
}
