package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

/**
 * The hold on the tile batches of one view change: batches wait until every READY draft of the change is computed, failed drafts
 * included, and the change has asked for all its frames; then they go to the pool in the order they came, and later ones go straight
 * there. The limit lets go of drafts that never finish, and a change with no drafts holds nothing.
 */
class ReadyPreviewHoldTest {
	private final List<String> ran = new ArrayList<>();
	private final List<Runnable> pool = new ArrayList<>();
	private final List<Runnable> limit = new ArrayList<>();

	private Runnable batch(String name) {
		return () -> this.ran.add(name);
	}

	private void runPool() {
		List<Runnable> queued = List.copyOf(this.pool);
		this.pool.clear();
		queued.forEach(Runnable::run);
	}

	@Test
	void batchesWaitForEveryDraftThenGoInTheirOrder() {
		var hold = new ReadyPreviewHold();
		Executor executor = hold.executor(this.pool::add);
		var map = new CompletableFuture<String>();
		var isometric = new CompletableFuture<String>();
		executor.execute(this.batch("map 1"));
		executor.execute(this.batch("map 2"));
		hold.await(map);
		executor.execute(this.batch("isometric 1"));
		hold.await(isometric);
		hold.seal(this.limit::add);
		assertEquals(0, this.pool.size(), "no batch goes to the pool while the drafts are computed");
		map.complete("map draft");
		assertEquals(0, this.pool.size(), "one computed draft is not enough");
		isometric.complete("isometric draft");
		this.runPool();
		assertEquals(List.of("map 1", "map 2", "isometric 1"), this.ran, "the batches go when the last draft is computed, in their order");
		executor.execute(this.batch("isometric 2"));
		this.runPool();
		assertEquals("isometric 2", this.ran.getLast(), "a batch after the hold let go goes straight to the pool");
	}

	@Test
	void aFailedDraftCountsAsComputed() {
		var hold = new ReadyPreviewHold();
		Executor executor = hold.executor(this.pool::add);
		var draft = new CompletableFuture<String>();
		executor.execute(this.batch("tile"));
		hold.await(draft);
		hold.seal(this.limit::add);
		draft.completeExceptionally(new IllegalStateException("superseded"));
		this.runPool();
		assertEquals(List.of("tile"), this.ran, "the tile does not wait for a draft that will never be shown");
	}

	@Test
	void nothingGoesBeforeTheChangeHasAskedForAllItsFrames() {
		var hold = new ReadyPreviewHold();
		Executor executor = hold.executor(this.pool::add);
		var map = new CompletableFuture<String>();
		executor.execute(this.batch("map"));
		hold.await(map);
		map.complete("map draft");
		assertEquals(0, this.pool.size(), "the other pane's draft may still be asked for");
		hold.seal(this.limit::add);
		this.runPool();
		assertEquals(List.of("map"), this.ran, "sealed with every draft computed, the hold lets go at once");
		assertEquals(0, this.limit.size(), "without starting the limit");
	}

	@Test
	void aChangeWithoutDraftsHoldsNothing() {
		var hold = new ReadyPreviewHold();
		Executor executor = hold.executor(this.pool::add);
		executor.execute(this.batch("tile"));
		hold.seal(this.limit::add);
		this.runPool();
		assertEquals(List.of("tile"), this.ran, "a view with no READY draft has its tile at once");
		assertEquals(0, this.limit.size());
	}

	@Test
	void theLimitLetsGoOfADraftThatTakesTooLong() {
		var hold = new ReadyPreviewHold();
		Executor executor = hold.executor(this.pool::add);
		var draft = new CompletableFuture<String>();
		executor.execute(this.batch("tile"));
		hold.await(draft);
		hold.seal(this.limit::add);
		assertEquals(1, this.limit.size(), "sealing with a draft on its way starts the limit");
		assertEquals(0, this.pool.size());
		this.limit.getFirst().run();
		this.runPool();
		assertEquals(List.of("tile"), this.ran, "the limit lets the tile go");
		draft.complete("late draft");
		this.runPool();
		assertEquals(List.of("tile"), this.ran, "and the late draft sends nothing twice");
	}

	@Test
	void theDefaultLimitIsTheFirstImageTime() throws InterruptedException {
		var hold = new ReadyPreviewHold();
		var released = new CountDownLatch(1);
		hold.executor(Runnable::run).execute(released::countDown);
		hold.await(new CompletableFuture<String>());
		long start = System.nanoTime();
		hold.seal();
		assertTrue(released.await(10, TimeUnit.SECONDS), "the tile goes after the limit");
		long waited = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
		assertTrue(waited >= ReadyPreviewHold.LIMIT_MILLIS - 5, "and not before it: " + waited + " ms");
		assertEquals(1000L, ReadyPreviewHold.LIMIT_MILLIS);
	}

	@Test
	void aChangeThatFailsStillLetsItsTilesGo() {
		assertThrows(IllegalStateException.class, () -> ReadyPreviewHold.around(hold -> {
			hold.executor(this.pool::add).execute(this.batch("map"));
			throw new IllegalStateException("the isometric pane failed");
		}));
		this.runPool();
		assertEquals(List.of("map"), this.ran, "the map's tile does not wait for a pane that was never asked for");
	}
}
