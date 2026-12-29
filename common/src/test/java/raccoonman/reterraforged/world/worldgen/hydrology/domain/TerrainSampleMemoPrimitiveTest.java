package raccoonman.reterraforged.world.worldgen.hydrology.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import it.unimi.dsi.fastutil.HashCommon;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;

class TerrainSampleMemoPrimitiveTest {
	private static final int[] RAW_FLOATS = {
		0x7fc03456, 0xffc01234, 0x80000000, 0, 0x7f800000, 0xff800000, 1, 0x807fffff, 0x3f800001
	};
	private static final long FAILURE_KEY = HydrologyDomainDescriptor.pack(-97, 113);

	@Test
	void exactRawTraceMatchesOldMemoAcrossCapacityAndPageBoundaries() {
		List<Long> special = specialCoordinates();
		int[] capacities = {0, 1, 2, 64, 65, 4097, IslandDomainResolver.DEFAULT_MEMO_CAPACITY};
		for (int capacity : capacities) {
			var pair = new TracePair(capacity, false);
			for (long point : special) pair.sample(point);
			int distinct = Math.min(capacity + 3, 8193);
			for (int i = 0; i < distinct; i++) pair.sample(HydrologyDomainDescriptor.pack(i, ~i));
			for (int i = distinct - 1; i >= 0; i--) pair.sample(HydrologyDomainDescriptor.pack(i, ~i));
			for (int attempt = 0; attempt < 4; attempt++) {
				for (long point : special) pair.sample(point);
				pair.sample(HydrologyDomainDescriptor.pack(Integer.MAX_VALUE - 7, Integer.MIN_VALUE + 11));
				pair.sample(HydrologyDomainDescriptor.pack(Integer.MIN_VALUE + 11, Integer.MAX_VALUE - 7));
			}
			pair.assertDelegateTrace();
		}
	}

	@Test
	void failedDelegateMutationsAndRetriesMatchBeforeAndAfterSaturation() {
		for (int capacity : new int[] {0, 1, 2, 64, 65}) {
			var pair = new TracePair(capacity, true);
			pair.sample(FAILURE_KEY);
			pair.sample(FAILURE_KEY);
			pair.sample(FAILURE_KEY);
			pair.sample(FAILURE_KEY);
			for (int i = 0; i < capacity + 2; i++) pair.sample(HydrologyDomainDescriptor.pack(i, -1));
			pair.sample(FAILURE_KEY);
			pair.sample(FAILURE_KEY);
			pair.assertDelegateTrace();

			var saturated = new TracePair(capacity, true);
			for (int i = 0; i < capacity; i++) saturated.sample(HydrologyDomainDescriptor.pack(i, -1));
			for (int attempt = 0; attempt < 6; attempt++) saturated.sample(FAILURE_KEY);
			saturated.assertDelegateTrace();
		}
	}

	@Test
	void recursiveDelegateAdmissionDoesNotAliasTheNextSnapshot() throws ReflectiveOperationException {
		for (int capacity : new int[] {1, 2, 65, 129}) {
			var pair = new TracePair(capacity, false, true);
			if (capacity >= 65) {
				for (int i = 2; i <= 64; i++) pair.sample(HydrologyDomainDescriptor.pack(i, -i));
			}
			pair.sample(HydrologyDomainDescriptor.pack(0, 0));
			if (capacity >= 65) assertNull(payload(pair.actual)[1], "recursive replacement must not allocate another page");
			pair.sample(HydrologyDomainDescriptor.pack(1, -1));
			pair.sample(HydrologyDomainDescriptor.pack(0, 0));
			pair.sample(HydrologyDomainDescriptor.pack(1, -1));
			pair.assertDelegateTrace();
		}
	}

	@Test
	void payloadPagesAreLazyBoundedAndNeverCopied() throws ReflectiveOperationException {
		TerrainSurfaceSampler source = (x, z, output) -> output.set(1, 2, 3, 4, x, z);
		var disabled = new TerrainSampleMemo(source, 0);
		var output = new TerrainSurfaceSampler.Sample();
		assertNull(payload(disabled));
		for (int i = 0; i < 100; i++) disabled.sample(i, -i, output);
		assertNull(payload(disabled));

		var failing = new TerrainSampleMemo(new RecordingSampler(true), 65);
		assertThrows(DelegateFailure.class, () -> failing.sample(-97, 113, output));
		assertNull(payload(failing));

		for (int capacity : new int[] {1, 2, 64, 65, 4097, IslandDomainResolver.DEFAULT_MEMO_CAPACITY}) {
			var memo = new TerrainSampleMemo(source, capacity);
			assertNull(payload(memo));
			int[][] table = null;
			var retainedPages = new ArrayList<int[]>();
			int allocatedEntries = 0;
			for (int i = 0; i < capacity; i++) {
				memo.sample(i, -i, output);
				if ((i & 63) == 0) {
					int[][] current = payload(memo);
					int pageIndex = i >>> 6;
					if (table != null && pageIndex < table.length) assertSame(table, current, "the outer table is replaced only when it is full");
					table = current;
					int doubled = 8;
					while (doubled <= pageIndex) doubled *= 2;
					assertEquals(Math.min((capacity + 63) / 64, doubled), table.length);
					int[] page = table[pageIndex];
					assertEquals(Math.min(64, capacity - i) * 6, page.length);
					retainedPages.add(page);
					allocatedEntries += page.length / 6;
					if (pageIndex + 1 < table.length) assertNull(table[pageIndex + 1]);
				}
				assertTrue(allocatedEntries >= i + 1);
				assertTrue(allocatedEntries <= Math.min(capacity, i + 1 + 63));
			}
			assertEquals(capacity, allocatedEntries);
			assertTrue((long) allocatedEntries * 6 * Integer.BYTES <= 6L * 1024 * 1024);
			for (int attempt = 0; attempt < 4; attempt++) {
				memo.sample(0, 0, output);
				memo.sample(capacity - 1, 1 - capacity, output);
				memo.sample(-1, 1, output);
				assertSame(table, payload(memo));
				for (int page = 0; page < table.length; page++) assertSame(retainedPages.get(page), table[page]);
			}
		}
	}

	private static int[][] payload(TerrainSampleMemo memo) throws ReflectiveOperationException {
		Field field = TerrainSampleMemo.class.getDeclaredField("snapshots");
		field.setAccessible(true);
		return (int[][]) field.get(memo);
	}

	private static List<Long> specialCoordinates() {
		var points = new ArrayList<Long>();
		points.add(HydrologyDomainDescriptor.pack(0, 0));
		points.add(HydrologyDomainDescriptor.pack(Integer.MIN_VALUE, -1));
		points.add(HydrologyDomainDescriptor.pack(Integer.MIN_VALUE, 1));
		points.add(HydrologyDomainDescriptor.pack(Integer.MAX_VALUE, 1));
		points.add(HydrologyDomainDescriptor.pack(-1, Integer.MIN_VALUE));
		points.add(HydrologyDomainDescriptor.pack(1, Integer.MAX_VALUE));
		int mask = HashCommon.arraySize(64, 0.75F) - 1;
		for (int i = 0, collisions = 0; collisions < 96; i++) {
			long key = HydrologyDomainDescriptor.pack(i ^ Integer.MIN_VALUE, Integer.rotateLeft(i, 13) ^ 0x5a5a);
			if (((int) HashCommon.mix(key) & mask) == 0) {
				points.add(key);
				collisions++;
			}
		}
		return points;
	}

	private static final class TracePair {
		private final RecordingSampler expectedSource;
		private final RecordingSampler actualSource;
		private final OldMemo expected;
		private final TerrainSampleMemo actual;
		private final TerrainSurfaceSampler.Sample expectedOutput = new TerrainSurfaceSampler.Sample();
		private final TerrainSurfaceSampler.Sample actualOutput = new TerrainSurfaceSampler.Sample();
		private int requests;

		private TracePair(int capacity, boolean failures) {
			this(capacity, failures, false);
		}

		private TracePair(int capacity, boolean failures, boolean recursive) {
			this.expectedSource = new RecordingSampler(failures);
			this.actualSource = new RecordingSampler(failures);
			this.expected = new OldMemo(this.expectedSource, capacity);
			this.actual = new TerrainSampleMemo(this.actualSource, capacity);
			if (recursive) {
				this.expectedSource.recursiveMemo = this.expected;
				this.actualSource.recursiveMemo = this.actual;
			}
		}

		private void sample(long key) {
			this.requests++;
			this.expectedOutput.set(11, 12, 13, 14, this.requests, -this.requests);
			this.actualOutput.set(11, 12, 13, 14, this.requests, -this.requests);
			int x = HydrologyDomainDescriptor.unpackX(key);
			int z = HydrologyDomainDescriptor.unpackZ(key);
			RuntimeException expectedFailure = attempt(this.expected, x, z, this.expectedOutput);
			RuntimeException actualFailure = attempt(this.actual, x, z, this.actualOutput);
			if (expectedFailure == null) {
				assertNull(actualFailure);
			} else {
				assertSame(this.expectedSource.failure, expectedFailure);
				assertSame(this.actualSource.failure, actualFailure);
				assertEquals(expectedFailure.getClass(), actualFailure.getClass());
				assertEquals(expectedFailure.getMessage(), actualFailure.getMessage());
			}
			assertEquals(this.expectedSource.calls.size(), this.actualSource.calls.size());
			assertEquals(Float.floatToRawIntBits(this.expectedOutput.continentEdge()), Float.floatToRawIntBits(this.actualOutput.continentEdge()));
			assertEquals(Float.floatToRawIntBits(this.expectedOutput.height()), Float.floatToRawIntBits(this.actualOutput.height()));
			assertEquals(Float.floatToRawIntBits(this.expectedOutput.shallowOcean()), Float.floatToRawIntBits(this.actualOutput.shallowOcean()));
			assertEquals(Float.floatToRawIntBits(this.expectedOutput.water()), Float.floatToRawIntBits(this.actualOutput.water()));
			assertEquals(this.expectedOutput.continentCellX(), this.actualOutput.continentCellX());
			assertEquals(this.expectedOutput.continentCellZ(), this.actualOutput.continentCellZ());
		}

		private void assertDelegateTrace() {
			assertEquals(this.expectedSource.calls, this.actualSource.calls);
			assertEquals(this.expectedSource.attempts, this.actualSource.attempts);
		}

		private static RuntimeException attempt(TerrainSurfaceSampler sampler, int x, int z, TerrainSurfaceSampler.Sample output) {
			try {
				sampler.sample(x, z, output);
				return null;
			} catch (RuntimeException failure) {
				return failure;
			}
		}
	}

	private static final class RecordingSampler implements TerrainSurfaceSampler {
		private final boolean failures;
		private final DelegateFailure failure = new DelegateFailure();
		private final List<Long> calls = new ArrayList<>();
		private final Map<Long, Integer> attempts = new HashMap<>();
		private TerrainSurfaceSampler recursiveMemo;

		private RecordingSampler(boolean failures) {
			this.failures = failures;
		}

		@Override
		public void sample(int blockX, int blockZ, Sample output) {
			long key = HydrologyDomainDescriptor.pack(blockX, blockZ);
			this.calls.add(key);
			int attempt = this.attempts.merge(key, 1, Integer::sum);
			int call = this.calls.size();
			if (this.recursiveMemo != null && key == 0 && attempt == 1) {
				this.recursiveMemo.sample(blockX, blockZ, new Sample());
			}
			output.set(raw(call), raw(call + 1), raw(call + 2), raw(call + 3), blockX ^ call, blockZ ^ attempt);
			if (this.failures && key == FAILURE_KEY && attempt % 3 != 0) throw this.failure;
		}

		private static float raw(int index) {
			return Float.intBitsToFloat(RAW_FLOATS[index % RAW_FLOATS.length]);
		}
	}

	private static final class DelegateFailure extends RuntimeException {
		private static final long serialVersionUID = 1L;

		private DelegateFailure() {
			super("delegate failed after updating output");
		}
	}

	// The pre-optimization implementation remains the differential oracle, including raw-bit snapshots and saturation, which
	// now starts the memo over (review B M3) instead of passing every later sample through.
	private static final class OldMemo implements TerrainSurfaceSampler {
		private final TerrainSurfaceSampler sampler;
		private final int capacity;
		private final Long2ObjectOpenHashMap<Snapshot> samples;

		private OldMemo(TerrainSurfaceSampler sampler, int capacity) {
			this.sampler = sampler;
			this.capacity = capacity;
			this.samples = new Long2ObjectOpenHashMap<>(Math.min(capacity, 64));
		}

		@Override
		public void sample(int blockX, int blockZ, Sample output) {
			long key = HydrologyDomainDescriptor.pack(blockX, blockZ);
			Snapshot hit = this.samples.get(key);
			if (hit != null) {
				hit.copyTo(output);
				return;
			}
			this.sampler.sample(blockX, blockZ, output);
			if (this.capacity > 0 && this.samples.size() >= this.capacity) this.samples.clear();
			if (this.samples.size() < this.capacity) this.samples.put(key, new Snapshot(output));
		}

		private record Snapshot(int continentEdge, int height, int shallowOcean, int water, int continentCellX, int continentCellZ) {
			private Snapshot(Sample sample) {
				this(Float.floatToRawIntBits(sample.continentEdge()), Float.floatToRawIntBits(sample.height()),
					Float.floatToRawIntBits(sample.shallowOcean()), Float.floatToRawIntBits(sample.water()),
					sample.continentCellX(), sample.continentCellZ());
			}

			private void copyTo(Sample output) {
				output.set(Float.intBitsToFloat(this.continentEdge), Float.intBitsToFloat(this.height),
					Float.intBitsToFloat(this.shallowOcean), Float.intBitsToFloat(this.water), this.continentCellX, this.continentCellZ);
			}
		}
	}
}
