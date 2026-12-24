package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.Set;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialBundle;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialResult;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialResultIdentity;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;

/**
 * The marks of a frame computed in column strips: read in parallel, with the same water and ownership as one pass over the frame,
 * one work budget for all strips, and a superseded frame fails whichever strip or step notices it.
 */
class RealisticMarksStripsTest {
	private static final int SIZE = 16;
	private final ExecutorService pool = Executors.newFixedThreadPool(4);

	@AfterEach
	void stop() {
		this.pool.shutdownNow();
	}

	@Test
	void stripsGiveTheMarksOfOnePass() {
		// Frames over the in-memory island of the stage 15 baseline: its channel, its lake, the dry islet and the unowned ground
		// around it, at block, lattice and coarse steps, in sizes the strips do not divide evenly.
		float[][] frames = { { -170.25F, -170.25F, 1.0F, 37 }, { -107.75F, -67.25F, 2.0F, 50 }, { -170.25F, -170.25F, 9.0F, 41 },
			{ -200.0F, -200.0F, 13.0F, 33 }, { -129.0F, -129.0F, 64.0F, 7 } };
		boolean water = false, owned = false, unowned = false;
		try (var preparation = new RealisticPreparation(Path.of("strips-in-memory"));
			var channel = Stage15PreviewCoverageBaseline.fixture(preparation, false, false, () -> {});
			var islet = Stage15PreviewCoverageBaseline.fixture(preparation, true, true, () -> {})) {
			for (var fixture : List.of(channel, islet)) {
				for (float[] frame : frames) {
					int size = (int) frame[3];
					RealisticMarks one = RealisticMarks.of(fixture.result(), frame[0], frame[1], frame[2], size);
					for (int i = 0; i < size * size; i++) {
						water |= one.water()[i] > 0.0F;
						owned |= one.owned()[i];
						unowned |= !one.owned()[i];
					}
					for (int strips : new int[] { 1, 3, 8, 64 }) {
						RealisticMarks striped = RealisticMarks.async(fixture.result(), frame[0], frame[1], frame[2], size, () -> true, this.pool,
							strips, 1L << 30).join();
						String at = " at step " + frame[2] + ", size " + size + ", " + strips + " strips";
						assertArrayEquals(one.water(), striped.water(), "the water of every pixel" + at);
						assertArrayEquals(one.owned(), striped.owned(), "the ownership of every pixel" + at);
					}
				}
			}
		}
		assertTrue(water && owned && unowned, "the frames hold water, owned and unowned pixels");
	}

	@Test
	void theStripsOfAFrameAreReadInParallel() {
		CountDownLatch two = new CountDownLatch(2);
		Set<Thread> readers = ConcurrentHashMap.newKeySet();
		AtomicBoolean overlapped = new AtomicBoolean();
		// Each strip's first query waits for a second strip to be reading too.
		FluvialResult result = result(() -> {
			if (!readers.add(Thread.currentThread())) return;
			two.countDown();
			try {
				if (two.await(5, TimeUnit.SECONDS)) overlapped.set(true);
			} catch (InterruptedException interrupted) {
				Thread.currentThread().interrupt();
			}
		});
		assertNotNull(RealisticMarks.async(result, -8.0F, 0.0F, 1.0F, SIZE, () -> true, this.pool, 4, 1L << 30).join());
		assertTrue(overlapped.get(), "two strips of the frame read at the same time");
	}

	@Test
	void theStripsOfAFrameSpendOneBudget() {
		// A unit for each pixel of the frame and one for its water query.
		long work = 2L * SIZE * SIZE;
		FluvialResult result = result(() -> {});
		assertNotNull(RealisticMarks.of(result, -8.0F, 0.0F, 1.0F, SIZE, () -> true, work), "one pass fits in the frame's work");
		assertThrows(IllegalStateException.class, () -> RealisticMarks.of(result, -8.0F, 0.0F, 1.0F, SIZE, () -> true, work - 1));
		assertNotNull(RealisticMarks.async(result, -8.0F, 0.0F, 1.0F, SIZE, () -> true, this.pool, 4, work).join(), "so do four strips");
		Throwable over = failure(RealisticMarks.async(result, -8.0F, 0.0F, 1.0F, SIZE, () -> true, this.pool, 4, work - 1));
		assertInstanceOf(IllegalStateException.class, over, "four strips spend the frame's budget together, not one budget each");
	}

	@Test
	void aSupersededFrameFailsWhicheverStripNoticesIt() {
		AtomicInteger queries = new AtomicInteger();
		AtomicBoolean current = new AtomicBoolean(true);
		FluvialResult result = result(() -> {
			if (queries.incrementAndGet() == 40) current.set(false);
		});
		Throwable superseded = failure(RealisticMarks.async(result, -8.0F, 0.0F, 1.0F, SIZE, current::get, this.pool, 4, 1L << 30));
		assertInstanceOf(CancellationException.class, superseded);
		assertTrue(queries.get() < SIZE * SIZE, "the strips stop instead of finishing the frame: " + queries.get() + " queries");
	}

	@Test
	void aFrameSupersededAfterItsLastPixelStillFails() {
		AtomicInteger queries = new AtomicInteger();
		AtomicBoolean current = new AtomicBoolean(true);
		FluvialResult result = result(() -> {
			if (queries.incrementAndGet() == SIZE * SIZE) current.set(false);
		});
		assertInstanceOf(CancellationException.class,
			failure(RealisticMarks.async(result, -8.0F, 0.0F, 1.0F, SIZE, current::get, this.pool, 4, 1L << 30)),
			"the frame is checked once more when its strips are done");
		queries.set(0);
		current.set(true);
		assertThrows(CancellationException.class, () -> RealisticMarks.of(result, -8.0F, 0.0F, 1.0F, SIZE, current::get),
			"as one pass checks it after its last pixel");
	}

	private static Throwable failure(CompletableFuture<RealisticMarks> frame) {
		CompletionException failure = assertThrows(CompletionException.class, frame::join);
		return failure.getCause();
	}

	// An island owning x < 0 with water where minX + minZ is even; its water query spends one unit a pixel.
	private static FluvialResult result(Runnable onQuery) {
		FluvialOverlay overlay = new FluvialOverlay() {
			@Override
			public boolean owns(float x, float z) {
				return x < 0.0F;
			}

			@Override
			public void mark(Cell cell, float x, float z) {
			}

			@Override
			public boolean compose(Cell cell, float x, float z) {
				return false;
			}
		};
		return new FluvialResult() {
			@Override
			public FluvialResultIdentity identity() {
				return null;
			}

			@Override
			public boolean ownsAnchor(int x, int z) {
				return false;
			}

			@Override
			public FluvialOverlay overlay() {
				return overlay;
			}

			@Override
			public boolean waterInFootprint(int minX, int minZ, int maxX, int maxZ) {
				onQuery.run();
				return ((minX + minZ) & 1) == 0;
			}

			@Override
			public FluvialBundle bundle() {
				return null;
			}

			@Override
			public void release() {
			}
		};
	}
}
