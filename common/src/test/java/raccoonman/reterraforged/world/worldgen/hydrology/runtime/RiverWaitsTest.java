package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.mojang.datafixers.util.Pair;

import net.minecraft.server.level.ChunkResult;
import net.minecraft.server.level.GenerationChunkHolder;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.biome.territory.BankGridsTest;
import raccoonman.reterraforged.world.worldgen.biome.territory.Site;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.PendingTile;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.RiverWaits.Answer;

class RiverWaitsTest {
	@BeforeAll static void bootstrap() { TestContexts.bootstrapMinecraft(); }

	private record Pending(Object cache, long queuedBy) implements PendingTile {}

	private static final class Holder extends GenerationChunkHolder {
		volatile Thread worker;
		final CompletableFuture<ChunkResult<ChunkAccess>> full = new CompletableFuture<>();
		ChunkStatus disk = ChunkStatus.EMPTY;
		ChunkAccess loaded;

		Holder(int x) {
			super(new ChunkPos(x, 0));
			increaseGenerationRefCount();
		}

		// Stand in for the scheduler's edge from this holder to its current worker.
		Answer checkGrid(LazyFluvialOverlay overlay) {
			return RiverWaits.scheduled(overlay, this, task -> task.thread == this.worker);
		}

		@Override public int getTicketLevel() { return 33; }
		@Override public int getQueueLevel() { return 33; }
		@Override public ChunkStatus getPersistedStatus() { return this.disk; }
		@Override public ChunkAccess getChunkIfPresentUnchecked(ChunkStatus status) {
			return status == ChunkStatus.FULL ? this.loaded : null;
		}
		@Override public List<Pair<ChunkStatus, CompletableFuture<ChunkResult<ChunkAccess>>>> getAllFutures() {
			var list = super.getAllFutures();
			list.set(ChunkStatus.FULL.getIndex(), Pair.of(ChunkStatus.FULL, this.full));
			return list;
		}
	}

	@Test
	void heldFullWorkEndsOnCompletionFailureCancellationOrLossOfTheHolder() {
		var target = new Holder(2);
		assertTrue(RiverWaits.pendingFull(target));
		target.full.complete(GenerationChunkHolder.UNLOADED_CHUNK);
		assertFalse(RiverWaits.pendingFull(target));
		var failed = new Holder(3);
		failed.full.completeExceptionally(new IllegalStateException("generation failed"));
		assertFalse(RiverWaits.pendingFull(failed));
		var cancelled = new Holder(4);
		cancelled.full.cancel(false);
		assertFalse(RiverWaits.pendingFull(cancelled));
		assertFalse(RiverWaits.pendingFull(null));
	}

	@Test
	void aLiveRequiredStepBlocksOnlyItsWorldAndOnlyUntilPublication() throws Exception {
		var world = new SyntheticLandmasses();
		var land = world.add(LazyFluvialOverlayTest.a());
		world.gate = new CountDownLatch(1);
		var target = new Holder(-8);
		var source = new Holder(0);
		var other = new Holder(-20);
		RiverWaits.Visible holders = pos -> pos == source.getPos().toLong() ? source : null;
		try (var overlay = world.overlay(LazyFluvialOverlayTest.RULES, 1);
				var pool = Executors.newSingleThreadExecutor()) {
			var preset = TestContexts.preset();
			var context = GeneratorContext.makeCached(preset, TestContexts.noise(preset), 0, TestContexts.TILE_SIZE,
				TestContexts.BATCH_COUNT, true, overlay);
			try {
				var cache = context.cache;
				assertEquals(Answer.OTHER, RiverWaits.check(world, overlay, cache, holders, target));
				var result = pool.submit(() -> cache.queueAtChunk(0, 0));
				try {
					TestDeadlines.await(() -> RiverWaits.check(world, overlay, cache, holders, target) == Answer.RIVERS,
						20, TimeUnit.SECONDS, "structure starts blocked on a river flight");
					assertEquals(Answer.OTHER, RiverWaits.check(world, overlay, cache, holders, other));
					assertEquals(Answer.OTHER, RiverWaits.check(world, overlay, new Object(), holders, target));
					target.disk = null;
					assertEquals(Answer.OTHER, RiverWaits.check(world, overlay, cache, holders, target));
					target.disk = ChunkStatus.FULL;
					assertEquals(Answer.OTHER, RiverWaits.check(world, overlay, cache, holders, target));
					target.disk = ChunkStatus.EMPTY;
					long start = System.nanoTime();
					var answer = RiverWaits.check(world, overlay, cache, holders, target);
					System.out.println("EDGE vanilla query ns=" + (System.nanoTime() - start));
					assertEquals(Answer.RIVERS, answer);
					assertEquals(land.id(), RiverWaits.proof(world, overlay, cache, holders, target).landmass());
					var field = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
					field.setAccessible(true);
					target.loaded = (LevelChunk) ((sun.misc.Unsafe) field.get(null)).allocateInstance(LevelChunk.class);
					assertEquals(Answer.READY, RiverWaits.check(world, overlay, cache, holders, target));
					target.loaded = null;
				} finally {
					world.gate.countDown();
				}
				TestDeadlines.get(result, 20, TimeUnit.SECONDS);
				assertNotNull(cache.provideAtChunk(0, 0));
				assertEquals(Answer.OTHER, RiverWaits.check(world, overlay, cache, holders, target));
			} finally {
				context.close();
			}
		}
	}

	@Test
	void onlyAJoiningChunkWhoseGridMakerWaitsOnTheLandmassCounts() throws Exception {
		var world = new SyntheticLandmasses();
		world.add(LazyFluvialOverlayTest.a());
		world.gate = new CountDownLatch(1);
		var slow = new CountDownLatch(1);
		var started = new CountDownLatch(1);
		var maker = new Holder(0);
		var joining = new Holder(1);
		var ordinary = new Holder(2);
		try (var overlay = world.overlay(LazyFluvialOverlayTest.RULES, 1);
				var pool = Executors.newFixedThreadPool(4)) {
			var river = BankGridsTest.sharedGrid(overlay, () -> {
				maker.worker = Thread.currentThread();
				overlay.owns(0, 0);
			});
			var other = BankGridsTest.sharedGrid(overlay, () -> {
				started.countDown();
				try {
					assertTrue(TestDeadlines.await(slow, 20, TimeUnit.SECONDS));
				} catch (InterruptedException interrupted) {
					throw new AssertionError(interrupted);
				}
			});
			var first = pool.submit(river);
			var second = pool.submit(other);
			try {
				assertTrue(TestDeadlines.await(started, 20, TimeUnit.SECONDS));
				TestDeadlines.await(() -> maker.checkGrid(overlay) == Answer.RIVERS, 20, TimeUnit.SECONDS, "grid maker in the overlay");
				var reader = pool.submit(() -> {
					joining.worker = Thread.currentThread();
					return river.call();
				});
				var unrelated = pool.submit(() -> {
					ordinary.worker = Thread.currentThread();
					return other.call();
				});
				TestDeadlines.await(() -> joining.checkGrid(overlay) == Answer.RIVERS, 20, TimeUnit.SECONDS, "second chunk joins the river grid");
				TestDeadlines.await(() -> ordinary.worker != null && ordinary.worker.getState() == Thread.State.WAITING,
					20, TimeUnit.SECONDS, "other chunk joins an ordinary slow grid");
				assertFalse(unrelated.isDone());
				assertEquals(Answer.OTHER, ordinary.checkGrid(overlay));
				assertFalse(reader.isDone());
				world.gate.countDown();
				slow.countDown();
				assertEquals(Site.NONE, TestDeadlines.get(reader, 20, TimeUnit.SECONDS));
				assertEquals(Site.NONE, TestDeadlines.get(unrelated, 20, TimeUnit.SECONDS));
			} finally {
				world.gate.countDown();
				slow.countDown();
			}
			assertEquals(Site.NONE, TestDeadlines.get(first, 20, TimeUnit.SECONDS));
			assertEquals(Site.NONE, TestDeadlines.get(second, 20, TimeUnit.SECONDS));
			assertEquals(Answer.OTHER, joining.checkGrid(overlay));
		}
	}

	@Test
	void aFailedSolveAlsoWithdrawsItsMark() throws Exception {
		var world = new SyntheticLandmasses();
		world.add(LazyFluvialOverlayTest.a()).mode = SyntheticLandmasses.Mode.UNAVAILABLE;
		world.gate = new CountDownLatch(1);
		var target = new Holder(0);
		var tile = new Pending(new Object(), target.getPos().toLong());
		try (var overlay = world.overlay(LazyFluvialOverlayTest.RULES, 1);
				var pool = Executors.newSingleThreadExecutor()) {
			var result = pool.submit(() -> overlay.intersects(0, 0, 10, 10, tile));
			try {
				TestDeadlines.await(() -> RiverWaits.check(world, overlay, tile.cache(), p -> target, target) == Answer.RIVERS,
					20, TimeUnit.SECONDS, "waiting before a failed solve");
			} finally {
				world.gate.countDown();
			}
			assertThrows(ExecutionException.class, () -> TestDeadlines.get(result, 20, TimeUnit.SECONDS));
			assertEquals(Answer.OTHER, RiverWaits.check(world, overlay, tile.cache(), p -> target, target));
		}
	}
}
