package raccoonman.reterraforged.server.hydrology;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import raccoonman.reterraforged.test.TestDeadlines;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.network.hydrology.HydrologyLimits;
import raccoonman.reterraforged.network.hydrology.HydrologyMapTile.Key;
import raccoonman.reterraforged.network.hydrology.HydrologyRiverTile;
import raccoonman.reterraforged.network.hydrology.HydrologyRiverTile.Detail;
import raccoonman.reterraforged.network.hydrology.HydrologyRiverTile.RiverKind;
import raccoonman.reterraforged.network.hydrology.HydrologyRiverTile.Segment;
import raccoonman.reterraforged.server.hydrology.ColdRiverDetails.Source;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelVectors;

class HydrologyColdRiverContractTest {
	private static final int TIMEOUT_SECONDS = 5;
	private static final long MIB = 1024 * 1024L;
	private static final Key ORIGIN = new Key(0, 0);
	private static final Key EAST = new Key(1, 0);

	@Test
	void coldTileReturnsPartialOnServerThreadWhileDecodeIsBlocked() throws Exception {
		var source = cold(1);
		var entered = new CountDownLatch(1);
		var release = new CountDownLatch(1);
		var decode = new AtomicReference<Decode>();
		try (var details = new ColdRiverDetails((id, hash) -> {
			decode.set(new Decode(id, hash, Thread.currentThread()));
			entered.countDown();
			awaitRelease(release);
			return vectorsAtWestEdge(ORIGIN, 5);
		}, (id, hash) -> null); var server = Executors.newSingleThreadExecutor(Thread.ofPlatform().name("cold-river-test-server").factory())) {
			try {
				Thread serverThread = TestDeadlines.get(server.submit(Thread::currentThread), TIMEOUT_SECONDS, TimeUnit.SECONDS);
				var request = server.submit(() -> details.tile(ORIGIN, List.of(source), true, Set.of()));
				assertTrue(TestDeadlines.await(entered, TIMEOUT_SECONDS, TimeUnit.SECONDS), "No cold river decode started");
				assertNotSame(serverThread, decode.get().thread());
				assertEquals(source.id(), decode.get().id());
				assertEquals(source.entryHash(), decode.get().hash());
				HydrologyRiverTile pending = TestDeadlines.get(request, TIMEOUT_SECONDS, TimeUnit.SECONDS);
				assertEquals(Detail.PARTIAL, pending.detail());
				assertTrue(pending.segments().isEmpty());
				release.countDown();
				var ready = server.submit(() -> awaitAvailable(details, ORIGIN, List.of(source)))
					.get(TestDeadlines.nanos(TIMEOUT_SECONDS + 1, TimeUnit.SECONDS), TimeUnit.NANOSECONDS);
				assertEquals(List.of(clippedAtWestEdge(5)), ready.segments());
			} finally {
				release.countDown();
			}
		}
	}

	@Test
	void coldDecodeStartsUseOneLowPriorityWorkerAndAreRateLimited() throws Exception {
		var a = cold(1);
		var b = cold(2);
		var c = cold(3);
		var starts = new LinkedBlockingQueue<DecodeStart>();
		try (var details = new ColdRiverDetails((id, hash) -> {
			Thread thread = Thread.currentThread();
			starts.add(new DecodeStart(id, thread, thread.getPriority(), System.nanoTime()));
			return vectorsAtWestEdge(ORIGIN, 5);
		}, (id, hash) -> null)) {
			details.tile(ORIGIN, List.of(a, b, c), true, Set.of());
			DecodeStart first = nextStart(starts);
			DecodeStart second = nextStart(starts);
			DecodeStart third = nextStart(starts);
			assertEquals(Set.of(a.id(), b.id(), c.id()), Set.of(first.id(), second.id(), third.id()));
			assertNotSame(Thread.currentThread(), first.thread());
			assertSame(first.thread(), second.thread());
			assertSame(first.thread(), third.thread());
			assertTrue(first.priority() < Thread.NORM_PRIORITY);
			assertTrue(second.priority() < Thread.NORM_PRIORITY);
			assertTrue(third.priority() < Thread.NORM_PRIORITY);
			assertDecodeSpacing(first, second);
			assertDecodeSpacing(second, third);
		}
	}

	@Test
	void crowdedTileFindsRiversBeyondTheFormerPerOwnerRowShare() throws Exception {
		var sources = new ArrayList<Source>();
		var vectors = new HashMap<String, ChannelVectors>();
		var expected = new ArrayList<Segment>();
		for (int i = 0; i < 110; i++) {
			var river = new Line(1, 5, (40 + i) * ChannelVectors.INDEX_CELL + 1, 3);
			var source = resident(i);
			sources.add(source);
			vectors.put(source.id(), indexedRows(List.of(river), false));
			expected.add(river.segment());
		}
		try (var details = new ColdRiverDetails((id, hash) -> { throw new AssertionError("Resident vectors were re-read"); }, (id, hash) -> vectors.get(id))) {
			var segments = awaitAvailable(details, ORIGIN, sources, vectors.keySet()).segments();
			assertEquals(110, segments.size(), "The crowded tile keeps one trunk segment per READY owner");
			assertEquals(expected, segments);
		}
	}

	@Test
	void tileRanksAcrossOwnersByOrderThenVisibleLengthAndReservesNativeTrunks() throws Exception {
		int cap = HydrologyLimits.MAX_RIVER_SEGMENTS;
		List<Line> dense = IntStream.range(1, cap + 1).mapToObj(z -> new Line(1, 5, z, 2)).toList();
		var varied = List.of(new Line(1, 2, 680, 6), new Line(1, 2, 681, 5), new Line(1, 20, 682, 2),
			new Line(-8192, 1, 683, 2), new Line(1, 30, 684, 1));
		var smallTrunk = new Line(1, 2, 800, 1);
		var longerOxbow = new Line(1, 25, 801, 1);
		var sources = List.of(resident(1), resident(2), resident(3));
		var vectors = Map.of(id(1), indexedRows(dense, false), id(2), indexedRows(varied, false),
			id(3), indexedRows(List.of(smallTrunk, longerOxbow), true));
		var expected = new ArrayList<Segment>();
		for (Line line : varied.subList(0, 3)) expected.add(line.segment());
		for (Line line : dense.subList(0, cap - 4)) expected.add(line.segment());
		expected.add(smallTrunk.segment());
		try (var details = new ColdRiverDetails((id, hash) -> { throw new AssertionError("Resident vectors were re-read"); }, (id, hash) -> vectors.get(id))) {
			assertEquals(expected, awaitAvailable(details, ORIGIN, sources, vectors.keySet()).segments());
		}
	}

	@Test
	void growingIndexKeepsCompletedAndInFlightProjectionsWithoutReDecode() throws Exception {
		var a = cold(2);
		var b = cold(3);
		var inserted = cold(1);
		var starts = new LinkedBlockingQueue<String>();
		var release = new CountDownLatch(1);
		var positions = Map.of(a.id(), 5, b.id(), 7, inserted.id(), 9);
		try (var details = new ColdRiverDetails((id, hash) -> {
			starts.add(id);
			if (id.equals(b.id())) awaitRelease(release);
			return vectorsAtWestEdge(ORIGIN, positions.get(id));
		}, (id, hash) -> null, vectors -> 128 * MIB)) {
			try {
				details.tile(ORIGIN, List.of(a, b), false, Set.of());
				assertEquals(a.id(), starts.poll(TIMEOUT_SECONDS, TimeUnit.SECONDS));
				assertEquals(b.id(), starts.poll(TIMEOUT_SECONDS, TimeUnit.SECONDS));
				var grown = List.of(inserted, a, b);
				var pending = details.tile(ORIGIN, grown, false, Set.of());
				assertEquals(Detail.PARTIAL, pending.detail());
				assertEquals(List.of(clippedAtWestEdge(5)), pending.segments());
				release.countDown();
				assertEquals(inserted.id(), starts.poll(TIMEOUT_SECONDS, TimeUnit.SECONDS));
				assertEquals(List.of(clippedAtWestEdge(9), clippedAtWestEdge(5), clippedAtWestEdge(7)),
					awaitAvailable(details, ORIGIN, grown).segments());
				assertTrue(starts.isEmpty(), "An unchanged source decoded again after index growth");
				assertEquals(0, details.retainedBytes());
			} finally {
				release.countDown();
			}
		}
	}

	@Test
	void residentContributionsPublishBeforeTheColdBacklogAndADeferredEntryRetries() throws Exception {
		var resident = resident(2);
		var sources = List.of(cold(1), resident);
		var residentIds = Set.of(resident.id());
		var entered = new CountDownLatch(1);
		var release = new CountDownLatch(1);
		var attempts = new AtomicInteger();
		try (var details = new ColdRiverDetails((id, hash) -> {
			if (attempts.incrementAndGet() == 1) {
				entered.countDown();
				awaitRelease(release);
				return null;
			}
			return vectorsAtWestEdge(ORIGIN, 5);
		}, (id, hash) -> vectorsAtWestEdge(ORIGIN, 9))) {
			try {
				details.tile(ORIGIN, sources, true, residentIds);
				assertTrue(TestDeadlines.await(entered, TIMEOUT_SECONDS, TimeUnit.SECONDS));
				var pending = details.tile(ORIGIN, sources, true, residentIds);
				assertEquals(Detail.PARTIAL, pending.detail());
				assertEquals(List.of(clippedAtWestEdge(9)), pending.segments());
				release.countDown();
				assertEquals(List.of(clippedAtWestEdge(5), clippedAtWestEdge(9)), awaitAvailable(details, ORIGIN, sources, residentIds).segments());
				assertEquals(2, attempts.get());
			} finally {
				release.countDown();
			}
		}
	}

	@Test
	void evictedResidentUsesTheSameSavedSourceWithoutInvalidatingCompletedTile() throws Exception {
		var source = new Source(id(1), cold(1).entryHash(), resident(1).storedFormHash());
		var sources = List.of(source);
		var residentIds = Set.of(source.id());
		var live = new AtomicReference<>(vectorsAtWestEdge(ORIGIN, 5));
		var firstLookup = new CountDownLatch(1);
		var release = new CountDownLatch(1);
		var decodes = new AtomicInteger();
		try (var details = new ColdRiverDetails((id, hash) -> {
			assertEquals(source.id(), id);
			assertEquals(source.entryHash(), hash);
			decodes.incrementAndGet();
			return vectorsAtWestEdge(ORIGIN, 5);
		}, (id, hash) -> {
			assertEquals(source.id(), id);
			assertEquals(source.storedFormHash(), hash);
			firstLookup.countDown();
			awaitRelease(release);
			return live.get();
		}, vectors -> 128 * MIB)) {
			try {
				details.tile(ORIGIN, sources, true, residentIds);
				assertTrue(TestDeadlines.await(firstLookup, TIMEOUT_SECONDS, TimeUnit.SECONDS));
				assertEquals(Detail.PARTIAL, details.tile(ORIGIN, sources, true, residentIds).detail());
				live.set(null);
				release.countDown();
				var fallback = awaitAvailable(details, ORIGIN, sources);
				assertEquals(List.of(clippedAtWestEdge(5)), fallback.segments());
				assertEquals(fallback, details.tile(ORIGIN, sources, true, residentIds));
				assertEquals(1, decodes.get());
				assertEquals(0, details.retainedBytes());
			} finally {
				release.countDown();
			}
		}
	}

	@Test
	void coldCacheEvictsLeastRecentlyUsedEntryAt64MiB() throws Exception {
		var a = cold(1);
		var b = cold(2);
		var c = cold(3);
		var bTile = new Key(0, 1);
		var cTile = new Key(0, 2);
		var stored = Map.of(a.entryHash(), vectorsAtWestEdge(EAST, 5), b.entryHash(), vectorsAtWestEdge(bTile, 5),
			c.entryHash(), vectorsAtWestEdge(cTile, 5));
		var decodes = new AtomicInteger();
		try (var details = new ColdRiverDetails((id, hash) -> {
			decodes.incrementAndGet();
			return stored.get(hash);
		}, (id, hash) -> null, vectors -> 24 * MIB)) {
			awaitAvailable(details, ORIGIN, List.of(a));
			awaitAvailable(details, bTile, List.of(b));
			assertTrue(details.cached(a.id(), a.entryHash()));
			assertTrue(details.cached(b.id(), b.entryHash()));
			assertEquals(48 * MIB, details.retainedBytes());

			HydrologyRiverTile warm = awaitAvailable(details, EAST, List.of(a));
			assertEquals(List.of(clippedAtWestEdge(5)), warm.segments());
			assertEquals(2, decodes.get(), "The distinct tile must reuse A's cached vectors");

			awaitAvailable(details, cTile, List.of(c));
			assertFalse(details.cached(b.id(), b.entryHash()), "B must be evicted after the distinct-tile hit on A");
			assertTrue(details.cached(a.id(), a.entryHash()));
			assertTrue(details.cached(c.id(), c.entryHash()));
			assertEquals(48 * MIB, details.retainedBytes());
		}
	}

	@Test
	void oversizedColdVectorsAreClippedWithoutDisplacingCachedOrLiveVectors() throws Exception {
		var regular = cold(1);
		var oversized = cold(2);
		var pinned = resident(3);
		var residentIds = Set.of(pinned.id());
		var pinnedVectors = vectorsAtWestEdge(ORIGIN, 9);
		var regularVectors = vectorsAtWestEdge(ORIGIN, 5);
		var largeVectors = vectorsAtWestEdge(ORIGIN, 7);
		var stored = Map.of(regular.entryHash(), regularVectors, oversized.entryHash(), largeVectors);
		var charges = Map.of(regularVectors, 24 * MIB, largeVectors, 128 * MIB, pinnedVectors, 48 * MIB);
		try (var details = new ColdRiverDetails((id, hash) -> stored.get(hash), (id, hash) -> pinnedVectors, charges::get)) {
			awaitAvailable(details, ORIGIN, List.of(regular));
			HydrologyRiverTile live = awaitAvailable(details, ORIGIN, List.of(pinned), residentIds);
			assertEquals(List.of(clippedAtWestEdge(9)), live.segments());
			assertEquals(24 * MIB, details.retainedBytes());

			HydrologyRiverTile combined = awaitAvailable(details, ORIGIN, List.of(oversized, pinned), residentIds);
			assertEquals(2, combined.segments().size());
			assertEquals(Set.of(clippedAtWestEdge(7), clippedAtWestEdge(9)), Set.copyOf(combined.segments()));
			assertFalse(details.cached(oversized.id(), oversized.entryHash()));
			assertTrue(details.cached(regular.id(), regular.entryHash()));
			assertEquals(24 * MIB, details.retainedBytes());
		}
	}

	private static void awaitRelease(CountDownLatch release) {
		try {
			assertTrue(TestDeadlines.await(release, 2 * TIMEOUT_SECONDS, TimeUnit.SECONDS), "The test did not release the blocked decode");
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new AssertionError("The blocked decode was interrupted", e);
		}
	}

	private static DecodeStart nextStart(LinkedBlockingQueue<DecodeStart> starts) throws InterruptedException {
		DecodeStart start = starts.poll(TIMEOUT_SECONDS, TimeUnit.SECONDS);
		assertNotNull(start, "No cold river decode started");
		return start;
	}

	private static void assertDecodeSpacing(DecodeStart earlier, DecodeStart later) {
		long nanos = later.nanos() - earlier.nanos();
		// Allow for scheduling between the throttle's timestamp and entry into the fake reader.
		assertTrue(nanos >= TimeUnit.MILLISECONDS.toNanos(480), () -> "Cold decodes started only "
			+ TimeUnit.NANOSECONDS.toMillis(nanos) + " ms apart");
	}

	private static HydrologyRiverTile awaitAvailable(ColdRiverDetails details, Key key, List<Source> sources) throws InterruptedException {
		return awaitAvailable(details, key, sources, Set.of());
	}

	private static HydrologyRiverTile awaitAvailable(ColdRiverDetails details, Key key, List<Source> sources, Set<String> residentIds) throws InterruptedException {
		long start = System.nanoTime();
		HydrologyRiverTile tile = details.tile(key, sources, true, residentIds);
		while (tile.detail() != Detail.AVAILABLE && System.nanoTime() - start < TestDeadlines.nanos(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
			Thread.sleep(5);
			tile = details.tile(key, sources, true, residentIds);
		}
		assertEquals(Detail.AVAILABLE, tile.detail(), () -> "Cold river detail did not become available for " + key);
		return tile;
	}

	private static Source cold(int index) {
		return new Source(id(index), ArtifactFingerprint.hashUtf8("cold river entry " + index), null);
	}

	private static Source resident(int index) {
		return new Source(id(index), null, ArtifactFingerprint.hashUtf8("resident stored form " + index).value());
	}

	private static String id(int index) {
		return String.format("%032x", index);
	}

	private static ChannelVectors vectorsAtWestEdge(Key key, int localZ) {
		int x = key.originX(), z = key.originZ() + localZ;
		return ChannelVectors.of(new int[] {0, 2}, new float[] {x - 1, x + 1}, new float[] {z, z},
			new float[2], new float[2], new float[2], new int[] {3}, new int[] {-1}, new byte[] {ChannelVectors.END_OCEAN},
			new float[0], new int[0], x - ChannelVectors.INDEX_CELL, key.originZ(), 2, 1, new int[] {0, 1, 2}, new int[] {0, 0});
	}

	private static Segment clippedAtWestEdge(int z) {
		return new Segment(0, z, 1, z, 3, RiverKind.ACTIVE);
	}

	private static ChannelVectors indexedRows(List<Line> lines, boolean lastIsOxbow) {
		int count = lines.size();
		int rows = lines.getLast().z() / ChannelVectors.INDEX_CELL + 1;
		int[] start = new int[count + 1], order = new int[count], receiving = new int[count];
		int[] offsets = new int[rows + 1], segments = new int[count];
		float[] x = new float[2 * count], z = new float[x.length];
		byte[] end = new byte[count];
		Arrays.fill(receiving, -1);
		Arrays.fill(end, ChannelVectors.END_OCEAN);
		for (int i = 0; i < count; i++) {
			Line line = lines.get(i);
			int vertex = 2 * i;
			start[i] = segments[i] = vertex;
			order[i] = line.order();
			x[vertex] = line.x0();
			x[vertex + 1] = line.x1();
			z[vertex] = z[vertex + 1] = line.z();
			offsets[line.z() / ChannelVectors.INDEX_CELL + 1]++;
		}
		start[count] = x.length;
		for (int i = 1; i < offsets.length; i++) offsets[i] += offsets[i - 1];
		byte[] kind = null;
		int[] parent = null;
		float[] age = null;
		if (lastIsOxbow) {
			kind = new byte[count];
			kind[count - 1] = ChannelVectors.KIND_OXBOW;
			parent = receiving.clone();
			parent[count - 1] = 0;
			end[count - 1] = ChannelVectors.END_CLOSED;
			age = new float[count];
		}
		return ChannelVectors.of(start, x, z, new float[x.length], new float[x.length], new float[x.length], order, receiving,
			end, kind, parent, age, new float[0], new int[0], 0, 0, 1, rows, offsets, segments);
	}

	private record Line(int x0, int x1, int z, int order) {
		Segment segment() {
			return new Segment(Math.max(0, this.x0), this.z, this.x1, this.z, this.order, RiverKind.ACTIVE);
		}
	}

	private record Decode(String id, ArtifactFingerprint hash, Thread thread) {
	}

	private record DecodeStart(String id, Thread thread, int priority, long nanos) {
	}
}
