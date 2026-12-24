package raccoonman.reterraforged.world.worldgen.hydrology.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigInteger;
import java.util.NoSuchElementException;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

class NearestCoarseLandTest {
	@Test
	void tiesUseSignedXThenSignedZRatherThanPackedLongOrder() {
		Set<Long> land = Set.of(pack(-1, -1), pack(-1, 0), pack(0, -1), pack(0, 0));
		var nearest = fixture(16, land);
		assertEquals(pack(-1, -1), nearest.nearest(-8, -8));
		assertEquals(OptionalLong.of(pack(-1, -1)), nearest.nearestWithin(-8, -8, 12));
		assertTrue(NearestCoarseLand.compareSigned(pack(-1, -1), pack(-1, 0)) < 0);
		assertTrue(Long.compare(pack(-1, -1), pack(-1, 0)) > 0, "fixture distinguishes packed ordering");
		assertTrue(NearestCoarseLand.compareSigned(pack(-1, Integer.MAX_VALUE), pack(0, Integer.MIN_VALUE)) < 0);
		assertEquals(0, NearestCoarseLand.compareSigned(pack(Integer.MIN_VALUE, Integer.MAX_VALUE), pack(Integer.MIN_VALUE, Integer.MAX_VALUE)));
		assertEquals(pack(0, 0), nearest.nearest(0, 0), "zero is a valid answer, not a sentinel");
		var minimumPacked = fixture(1, Set.of(pack(Integer.MIN_VALUE, 0)));
		assertEquals(Long.MIN_VALUE, minimumPacked.nearest(Integer.MIN_VALUE, 0));
		assertEquals(OptionalLong.of(Long.MIN_VALUE), minimumPacked.nearestWithin(Integer.MIN_VALUE, 0, 0));
	}

	@Test
	void laterRingsCanContainABetterNodeOrAnEqualDistanceSignedWinner() {
		var outsideFirstRing = fixture(16, Set.of(pack(-1, -1), pack(2, 0)));
		assertEquals(pack(2, 0), outsideFirstRing.nearest(7, 7));
		assertEquals(pack(2, 0), outsideFirstRing.nearest(7, 7, pack(-1, -1)));
		var equalDistanceLater = fixture(1, Set.of(pack(3, 4), pack(-5, 0)));
		assertEquals(pack(-5, 0), equalDistanceLater.nearest(0, 0));
		assertEquals(pack(-5, 0), equalDistanceLater.nearest(0, 0, pack(3, 4)));
		assertEquals(OptionalLong.of(pack(-5, 0)), equalDistanceLater.nearestWithin(0, 0, 5));
	}

	@Test
	void aWitnessNeverChangesTheExactNearestAnswer() {
		Set<Long> land = Set.of(pack(-4, -2), pack(-1, 3), pack(0, 0), pack(2, -3), pack(5, 1));
		var nearest = fixture(7, land);
		for (int z = -21; z <= 21; z += 7) {
			for (int x = -21; x <= 21; x += 7) {
				long expected = oracle(land, 7, x, z);
				assertEquals(expected, nearest.nearest(x, z));
				for (long witness : land) assertEquals(expected, nearest.nearest(x, z, witness));
			}
		}
		assertThrows(IllegalArgumentException.class, () -> nearest.nearest(0, 0, pack(1, 1)));
	}

	@Test
	void radiusIsInclusiveAndAnEmptyDiskDoesNotSampleOutsideIt() {
		var nearest = fixture(1, Set.of(pack(3, 4)));
		assertEquals(OptionalLong.empty(), nearest.nearestWithin(0, 0, 4));
		assertEquals(OptionalLong.of(pack(3, 4)), nearest.nearestWithin(0, 0, 5));
		assertTrue(NearestCoarseLand.within(pack(3, 4), 1, 0, 0, 5));
		assertFalse(NearestCoarseLand.within(pack(3, 4), 1, 0, 0, 4));
		assertEquals(OptionalLong.of(pack(3, 4)), nearest.nearestWithin(3, 4, 0));
		assertEquals(OptionalLong.empty(), nearest.nearestWithin(3, 3, 0));

		var calls = new AtomicInteger();
		var sea = new NearestCoarseLand(16, (x, z, output) -> {
			assertTrue(NearestCoarseLand.within(pack(x / 16, z / 16), 16, 7, -9, 23));
			calls.incrementAndGet();
			output.set(1, 0, 0.25F, 0.5F, 0, 0);
		}, () -> false);
		assertEquals(OptionalLong.empty(), sea.nearestWithin(7, -9, 23));
		assertTrue(calls.get() > 0 && calls.get() < 25);
		assertThrows(IllegalArgumentException.class, () -> sea.nearestWithin(0, 0, -1));
	}

	@Test
	void fullIntCoordinatesUseUnsignedSquaresAndTheSixtyFifthBit() {
		int spacing = Integer.MAX_VALUE;
		Set<Long> land = Set.of(pack(-1, 1), pack(1, -1), pack(1, 1));
		var nearest = fixture(spacing, land);
		assertEquals(pack(-1, 1), nearest.nearest(Integer.MIN_VALUE, Integer.MIN_VALUE, pack(1, 1)));
		assertEquals(oracle(land, spacing, Integer.MIN_VALUE, Integer.MIN_VALUE), nearest.nearest(Integer.MIN_VALUE, Integer.MIN_VALUE));
		assertEquals(OptionalLong.empty(), nearest.nearestWithin(Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MAX_VALUE));
		assertFalse(NearestCoarseLand.within(pack(1, 1), spacing, Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MAX_VALUE));
		assertFalse(NearestCoarseLand.within(pack(-1, -1), spacing, Integer.MIN_VALUE, Integer.MIN_VALUE, 1));
		assertTrue(NearestCoarseLand.within(pack(-1, -1), spacing, Integer.MIN_VALUE, Integer.MIN_VALUE, 2));
		for (int x : new int[] {Integer.MIN_VALUE, -1, 0, 1, Integer.MAX_VALUE}) {
			for (int z : new int[] {Integer.MIN_VALUE, -1, 0, 1, Integer.MAX_VALUE}) {
				long expected = oracle(land, spacing, x, z);
				assertEquals(expected, nearest.nearest(x, z));
				for (long witness : land) assertEquals(expected, nearest.nearest(x, z, witness));
			}
		}

		var farCorner = fixture(spacing, Set.of(pack(1, 1)));
		assertEquals(pack(1, 1), farCorner.nearest(Integer.MIN_VALUE, Integer.MIN_VALUE));
		assertEquals(pack(1, 1), farCorner.nearest(Integer.MIN_VALUE, Integer.MIN_VALUE, pack(1, 1)));
	}

	@Test
	void integerBoundariesExcludeUnrepresentableGridNodesWithoutSampling() {
		int spacing = 128;
		int min = Integer.MIN_VALUE / spacing, max = Integer.MAX_VALUE / spacing;
		var calls = new AtomicInteger();
		var nearest = new NearestCoarseLand(spacing, (x, z, output) -> {
			calls.incrementAndGet();
			output.set(1, x == Integer.MIN_VALUE && z == max * spacing ? 1 : 0, 0.25F, 0.5F, 0, 0);
		}, () -> false);
		assertFalse(nearest.isLand(min - 1, 0));
		assertFalse(nearest.isLand(max + 1, 0));
		assertEquals(0, calls.get());
		assertFalse(NearestCoarseLand.within(pack(max + 1, 0), spacing, Integer.MAX_VALUE, 0, Integer.MAX_VALUE));
		assertEquals(pack(min, max), nearest.nearest(Integer.MIN_VALUE, Integer.MAX_VALUE));
		assertEquals(OptionalLong.empty(), nearest.nearestWithin(Integer.MIN_VALUE, Integer.MAX_VALUE, 126));
		assertEquals(OptionalLong.of(pack(min, max)), nearest.nearestWithin(Integer.MIN_VALUE, Integer.MAX_VALUE, 127));
		assertThrows(IllegalArgumentException.class, () -> nearest.nearest(0, 0, pack(max + 1, 0)));
	}

	@Test
	void cancellationStopsAnUnboundedSeaSearchAndAlsoStopsCachedQueries() {
		var calls = new AtomicInteger();
		var nearest = new NearestCoarseLand(1, (x, z, output) -> {
			calls.incrementAndGet();
			output.set(1, 0, 0.25F, 0.5F, 0, 0);
		}, () -> calls.get() >= 8);
		assertThrows(CancellationException.class, () -> nearest.nearest(0, 0));
		assertEquals(8, calls.get());

		var cancelled = new AtomicBoolean();
		var cached = new NearestCoarseLand(1, (x, z, output) -> output.set(1, 1, 0.25F, 0.5F, 0, 0), cancelled::get);
		assertTrue(cached.isLand(0, 0));
		cancelled.set(true);
		assertThrows(CancellationException.class, () -> cached.isLand(0, 0));
		assertThrows(CancellationException.class, () -> cached.nearestWithin(0, 0, 0));
	}

	/** Review B M3: a full memo starts over and keeps caching, instead of passing every new sample through for good. */
	@Test
	void aFullMemoStartsOverAndKeepsCachingNewSamples() {
		int capacity = 262_144;
		var calls = new AtomicInteger();
		var nearest = new NearestCoarseLand(1, (x, z, output) -> {
			calls.incrementAndGet();
			output.set(1, x & 1, 0.25F, 0.5F, 0, 0);
		}, () -> false);
		for (int x = 0; x < capacity; x++) assertEquals((x & 1) != 0, nearest.isLand(x, 0));
		assertEquals(capacity, calls.get());
		assertFalse(nearest.isLand(0, 0));
		assertTrue(nearest.isLand(1, 0));
		assertEquals(capacity, calls.get(), "hits before saturation");
		assertFalse(nearest.isLand(capacity, 0));
		assertEquals(capacity + 1, calls.get());
		for (int attempt = 1; attempt <= 3; attempt++) assertFalse(nearest.isLand(capacity, 0));
		assertEquals(capacity + 1, calls.get(), "the sample that saturated the memo is cached after it starts over");
		assertFalse(nearest.isLand(0, 0));
		assertFalse(nearest.isLand(0, 0));
		assertEquals(capacity + 2, calls.get(), "older samples are sampled once more, then cached again");
	}

	@Test
	void predicateUsesTheExactSampleLandTestAndFailuresAreNotCached() {
		var nearest = new NearestCoarseLand(1, (x, z, output) -> output.set(x == 1 ? 0.25F : x == 3 ? Float.NaN : 1,
			x == 2 ? 0.5F : x == 4 ? Float.NaN : 1, 0.25F, 0.5F, 9, 9), () -> false);
		assertTrue(nearest.isLand(0, 0));
		for (int x = 1; x <= 4; x++) assertFalse(nearest.isLand(x, 0));
		var calls = new AtomicInteger();
		var failure = new IllegalStateException("sample failed");
		var retries = new NearestCoarseLand(1, (x, z, output) -> {
			if (calls.incrementAndGet() == 1) throw failure;
			output.set(1, 1, 0.25F, 0.5F, 0, 0);
		}, () -> false);
		assertSame(failure, assertThrows(IllegalStateException.class, () -> retries.isLand(0, 0)));
		assertTrue(retries.isLand(0, 0));
		assertTrue(retries.isLand(0, 0));
		assertEquals(2, calls.get());
	}

	@Test
	void aFiniteEmptyRepresentableGridHasAnExplicitNoLandOutcome() {
		var calls = new AtomicInteger();
		var empty = new NearestCoarseLand(Integer.MAX_VALUE, (x, z, output) -> {
			calls.incrementAndGet();
			output.set(1, 0, 0.25F, 0.5F, 0, 0);
		}, () -> false);
		assertThrows(NoSuchElementException.class, () -> empty.nearest(0, 0));
		assertEquals(9, calls.get(), "this synthetic grid contains only three by three representable nodes");
		assertThrows(IllegalArgumentException.class, () -> new NearestCoarseLand(0, (x, z, output) -> {}, () -> false));
		assertThrows(IllegalArgumentException.class, () -> NearestCoarseLand.within(pack(0, 0), 1, 0, 0, -1));
	}

	private static NearestCoarseLand fixture(int spacing, Set<Long> land) {
		return new NearestCoarseLand(spacing, (x, z, output) -> {
			assertEquals(0, x % spacing);
			assertEquals(0, z % spacing);
			output.set(1, land.contains(pack(x / spacing, z / spacing)) ? 1 : 0, 0.25F, 0.5F, 0, 0);
		}, () -> false);
	}

	private static long oracle(Set<Long> land, int spacing, int x, int z) {
		Long best = null;
		BigInteger square = null;
		for (long node : land) {
			BigInteger dx = BigInteger.valueOf((long) HydrologyDomainDescriptor.unpackX(node) * spacing - x);
			BigInteger dz = BigInteger.valueOf((long) HydrologyDomainDescriptor.unpackZ(node) * spacing - z);
			BigInteger candidate = dx.multiply(dx).add(dz.multiply(dz));
			if (best == null || candidate.compareTo(square) < 0 || candidate.equals(square) && NearestCoarseLand.compareSigned(node, best) < 0) {
				best = node;
				square = candidate;
			}
		}
		return best;
	}

	private static long pack(int x, int z) {
		return HydrologyDomainDescriptor.pack(x, z);
	}
}
