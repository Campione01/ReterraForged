package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

/** What the game holds, as the JVM's own collections show it. */
class GameHeapTest {
	private static final int NEW_OBJECTS = 0, MARKING = 1;

	/** Two collectors like those of G1. A run counts at once and can be reported a little later. */
	private static final class Collectors implements HeapCeiling.Collections {
		final long[] runs = new long[2];
		final HeapCeiling.Left[] left = new HeapCeiling.Left[2];

		void ran(int collector, long endMillis, long usedBytes) {
			this.left[collector] = new HeapCeiling.Left(++this.runs[collector], endMillis, usedBytes);
		}

		@Override public long[] completed() { return this.runs.clone(); }
		@Override public boolean whole(int collector) { return collector == MARKING; }
		@Override public boolean freesNewObjects(int collector) { return collector == NEW_OBJECTS; }
		@Override public HeapCeiling.@Nullable Left last(int collector) { return this.left[collector]; }
	}

	private final Collectors jvm = new Collectors();
	private final GameHeap game = new GameHeap(this.jvm);
	private final Object solve = new Object(), other = new Object();

	private long most() { return this.game.mostBytes(null, 0L); }

	@Test
	void theRegionsOfThisJvmAreKnown() {
		long region = new HeapCeiling.Jvm().regionBytes();
		boolean collectsRegions = java.lang.management.ManagementFactory.getGarbageCollectorMXBeans().stream().anyMatch(bean -> bean.getName().startsWith("G1"));
		assertEquals(collectsRegions, region > 0L);
		assertTrue(!collectsRegions || region >= 1L << 20 && Long.bitCount(region) == 1, () -> region + " bytes");
	}

	@Test
	void whatTheWorkspacesHeldAtTheCollectionIsNotTheGames() {
		assertTrue(this.game.observed());
		assertEquals(GameHeap.UNKNOWN, this.most(), "nothing has been collected yet");
		this.game.holds(this.solve, 300L);
		this.game.holds(this.other, 50L);
		this.jvm.ran(NEW_OBJECTS, 1L, 1_000L);
		assertEquals(650L, this.most());
		this.game.holds(this.solve, 700L);
		assertEquals(650L, this.most(), "what a solve has allocated since was not in the heap then");
		this.jvm.ran(NEW_OBJECTS, 2L, 1_350L);
		assertEquals(600L, this.most());

		// Nobody knows whether the arrays were still there when the collection ran.
		this.game.holds(this.solve, 400L);
		assertEquals(900L, this.most());
		assertEquals(1_000L, this.game.mostBytes(this.solve, 300L), "its owner says that it has let go of more");
		assertEquals(900L, this.game.mostBytes(this.solve, 500L), "it may have allocated more, but only since");
		this.game.holds(this.solve, 800L);
		assertEquals(900L, this.most());
		this.game.holds(this.other, 0L);
		assertEquals(950L, this.most(), "a closed workspace");
		this.jvm.ran(NEW_OBJECTS, 3L, 1_300L);
		assertEquals(500L, this.most());
		this.jvm.ran(NEW_OBJECTS, 4L, 700L);
		assertEquals(0L, this.most(), "never less than nothing");
	}

	@Test
	void aMarkingShowsSomethingOnlyWhenTheFigureFalls() {
		this.jvm.ran(MARKING, 1L, 900L);
		assertEquals(900L, this.most(), "better than nothing");
		this.jvm.ran(NEW_OBJECTS, 2L, 600L);
		assertEquals(600L, this.most());
		this.jvm.ran(MARKING, 3L, 800L);
		assertEquals(600L, this.most(), "it counts all garbage since the last collection");
		assertEquals(2L, this.game.counted());
		assertEquals(600L, this.game.usedBytes());
		this.jvm.ran(MARKING, 4L, 500L);
		assertEquals(500L, this.most(), "whole regions were empty");
		this.jvm.ran(NEW_OBJECTS, 5L, 640L);
		assertEquals(640L, this.most(), "the game holds more now");
		// Between two looks: the marking was the earlier one.
		this.jvm.ran(NEW_OBJECTS, 9L, 700L);
		this.jvm.ran(MARKING, 8L, 450L);
		assertEquals(700L, this.most());
		assertEquals(7L, this.game.collections());
		assertEquals(7L, this.game.counted());
	}

	@Test
	void aRunCountsOnceAndNotBeforeItIsReported() {
		this.game.holds(this.solve, 100L);
		this.jvm.ran(NEW_OBJECTS, 1L, 1_000L);
		assertEquals(900L, this.most());
		this.jvm.runs[NEW_OBJECTS]++;
		this.game.holds(this.solve, 400L);
		assertEquals(900L, this.most(), "the report is still that of the run before");
		assertEquals(1L, this.game.collections());
		this.jvm.left[NEW_OBJECTS] = new HeapCeiling.Left(2L, 2L, 1_200L);
		assertEquals(800L, this.most());
		assertEquals(2L, this.game.collections());

		// The pauses of ZGC report nothing.
		this.jvm.runs[MARKING]++;
		assertEquals(800L, this.most());
		assertEquals(2L, this.game.collections());
		this.game.forget();
		assertEquals(GameHeap.UNKNOWN, this.most(), "another world");
		assertEquals(GameHeap.UNKNOWN, this.game.usedBytes());
		this.jvm.ran(NEW_OBJECTS, 3L, 1_100L);
		assertEquals(700L, this.most(), "a workspace that is open all the while keeps its share");
	}

	@Test
	void theCollectorsOfThisJvmAreRead() {
		var here = new HeapCeiling.Jvm();
		assertFalse(HeapCeiling.Jvm.freesNewObjects("G1 Concurrent GC"));
		assertTrue(HeapCeiling.Jvm.freesNewObjects("G1 Young Generation") && HeapCeiling.Jvm.freesNewObjects("G1 Old Generation"));
		var real = new GameHeap(here);
		assertTrue(real.observed());
		long before = real.collections();
		System.gc();
		assertTrue(real.collections() > before);
		long most = real.mostBytes(null, 0L);
		assertTrue(most > 0L && most < Runtime.getRuntime().maxMemory(), () -> most + " bytes");
		for (int i = 0; i < here.completed().length; i++) {
			var left = here.last(i);
			if (left == null) continue;
			assertEquals(here.completed()[i], left.run(), "the number of a run is the count after it");
		}
		assertFalse(new GameHeap(HeapCeiling.Collections.NONE).observed());
		assertEquals(GameHeap.UNKNOWN, new GameHeap(HeapCeiling.Collections.NONE).mostBytes(null, 0L));
	}
}
