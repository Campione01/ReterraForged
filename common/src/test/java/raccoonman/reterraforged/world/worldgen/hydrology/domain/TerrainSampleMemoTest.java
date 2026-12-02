package raccoonman.reterraforged.world.worldgen.hydrology.domain;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.IslandDomainResolver.OceanGuardBandException;

class TerrainSampleMemoTest {
	private static final IslandDomainFingerprint FINGERPRINT = new IslandDomainFingerprint("1".repeat(64));

	@Test
	void bothSignedCoordinatesKeyIndependentRawSnapshots() {
		var calls = new AtomicInteger();
		TerrainSurfaceSampler terrain = (x, z, output) -> {
			calls.incrementAndGet();
			output.set(Float.intBitsToFloat(0x7fc03456), -0.0F, Float.NEGATIVE_INFINITY,
				Float.intBitsToFloat(0xffc01234), x, z);
		};
		var memo = new TerrainSampleMemo(terrain, 8);
		var scratch = new TerrainSurfaceSampler.Sample();
		int[][] points = {{0, 0}, {Integer.MIN_VALUE, -1}, {Integer.MIN_VALUE, 1}, {Integer.MAX_VALUE, 1}};
		for (int[] point : points) memo.sample(point[0], point[1], scratch);
		for (int[] point : points) {
			scratch.set(1, 2, 3, 4, 5, 6);
			memo.sample(point[0], point[1], scratch);
			assertEquals(0x7fc03456, Float.floatToRawIntBits(scratch.continentEdge()));
			assertEquals(0x80000000, Float.floatToRawIntBits(scratch.height()));
			assertEquals(0xff800000, Float.floatToRawIntBits(scratch.shallowOcean()));
			assertEquals(0xffc01234, Float.floatToRawIntBits(scratch.water()));
			assertEquals(point[0], scratch.continentCellX());
			assertEquals(point[1], scratch.continentCellZ());
		}
		assertEquals(points.length, calls.get());
	}

	@Test
	void saturationStartsTheMemoOverAndRetainsNewSamples() {
		// Review B M3: a full memo used to pass every new sample through for good; it now starts over.
		Map<Integer, Integer> counts = new HashMap<>();
		var memo = new TerrainSampleMemo((x, z, output) -> output.set(1, 2, 3, 4, x, counts.merge(z, 1, Integer::sum)), 2);
		var scratch = new TerrainSurfaceSampler.Sample();
		for (int attempt = 1; attempt <= 2; attempt++) {
			for (int z = 0; z < 2; z++) {
				memo.sample(17, z, scratch);
				assertEquals(17, scratch.continentCellX());
				assertEquals(1, scratch.continentCellZ(), "hits while not full");
			}
		}
		for (int attempt = 1; attempt <= 3; attempt++) {
			memo.sample(17, 2, scratch);
			assertEquals(1, scratch.continentCellZ(), "the sample that filled it over is retained");
		}
		memo.sample(17, 0, scratch);
		assertEquals(2, scratch.continentCellZ(), "samples from before the restart are taken once more");
		memo.sample(17, 0, scratch);
		assertEquals(2, scratch.continentCellZ());
		assertEquals(Map.of(0, 2, 1, 1, 2, 1), counts);
	}

	@Test
	void exactDescriptorAndProgressMatchBypassAcrossCoarseAndRefinementPaths() {
		// At x=0, z=0 is LAND while z=1024 is not: dropping Z from the key cannot preserve this island.
		TerrainSurfaceSampler terrain = rectangle(768);
		var coarse = new IslandDomainResolver.Config(256, 16, 2, 10_000, 16, 4096, true, false);
		var refined = new IslandDomainResolver.Config(256, 16, 2, 200_000, 16, 4096, false, false);
		for (var config : List.of(coarse, refined)) {
			var direct = resolve(new IslandDomainResolver(config, 0), terrain, 42, FINGERPRINT);
			var memoized = resolve(new IslandDomainResolver(config), terrain, 42, FINGERPRINT);
			assertDescriptor(direct.domain(), memoized.domain());
			assertEquals(direct.progress(), memoized.progress());
			assertTrue(memoized.calls() < direct.calls(), "delegate calls: " + memoized.calls() + " vs " + direct.calls());
			assertEquals(35, memoized.domain().coarseLandMask().length);
		}
	}

	@Test
	void sameResolverDoesNotReuseSamplesFromACompletedResolve() {
		var config = IslandDomainResolver.Config.production();
		var resolver = new IslandDomainResolver(config);
		var otherPreset = new IslandDomainFingerprint("2".repeat(64));
		var large = resolve(resolver, rectangle(768), 42, FINGERPRINT);
		var small = resolve(resolver, rectangle(256), 9, otherPreset);
		var direct = resolve(new IslandDomainResolver(config, 0), rectangle(256), 9, otherPreset);
		assertEquals(35, large.domain().coarseLandMask().length);
		assertEquals(15, small.domain().coarseLandMask().length);
		assertDescriptor(direct.domain(), small.domain());
	}

	@Test
	void guardFailureMatchesBypassExactly() {
		var config = IslandDomainResolver.Config.production();
		TerrainSurfaceSampler split = (x, z, output) -> {
			boolean first = x >= -128 && x <= 128;
			boolean second = x >= 160 && x <= 320;
			output.set(1, Math.abs(z) <= 128 && (first || second) ? 1 : 0, 0.25F, 0.5F, second ? 1 : 0, -2);
		};
		var directCalls = new AtomicInteger();
		var memoCalls = new AtomicInteger();
		var direct = assertThrows(OceanGuardBandException.class,
			() -> new IslandDomainResolver(config, 0).resolve(request(split, directCalls, 42, FINGERPRINT, new ArrayList<>())));
		var memoized = assertThrows(OceanGuardBandException.class,
			() -> new IslandDomainResolver(config).resolve(request(split, memoCalls, 42, FINGERPRINT, new ArrayList<>())));
		assertEquals(256, direct.x());
		assertEquals(0, direct.z());
		assertEquals(16, direct.spacing());
		assertEquals(direct.x(), memoized.x());
		assertEquals(direct.z(), memoized.z());
		assertEquals(direct.spacing(), memoized.spacing());
		assertEquals(direct.getMessage(), memoized.getMessage());
		assertTrue(memoCalls.get() < directCalls.get());
	}

	private static TerrainSurfaceSampler rectangle(int zExtent) {
		return (x, z, output) -> output.set(1, Math.abs(x) <= 512 && Math.abs(z) <= zExtent ? 1 : 0, 0.25F, 0.5F, -6, 3);
	}

	private static Observed resolve(IslandDomainResolver resolver, TerrainSurfaceSampler terrain, long seed, IslandDomainFingerprint fingerprint) {
		var calls = new AtomicInteger();
		List<IslandDomainResolver.Progress> progress = new ArrayList<>();
		var descriptor = resolver.resolve(request(terrain, calls, seed, fingerprint, progress));
		return new Observed(descriptor, calls.get(), progress);
	}

	private static IslandDomainResolver.Request request(TerrainSurfaceSampler terrain, AtomicInteger calls, long seed,
		IslandDomainFingerprint fingerprint, List<IslandDomainResolver.Progress> progress) {
		return new IslandDomainResolver.Request(seed, fingerprint, 0, 0, (x, z, output) -> {
			calls.incrementAndGet();
			terrain.sample(x, z, output);
		}, () -> false, progress::add);
	}

	private static void assertDescriptor(HydrologyDomainDescriptor expected, HydrologyDomainDescriptor actual) {
		assertEquals(expected.id(), actual.id());
		assertEquals(expected.seed(), actual.seed());
		assertEquals(expected.presetFingerprint(), actual.presetFingerprint());
		assertEquals(expected.algorithmVersion(), actual.algorithmVersion());
		assertEquals(expected.canonicalAnchorX(), actual.canonicalAnchorX());
		assertEquals(expected.canonicalAnchorZ(), actual.canonicalAnchorZ());
		assertEquals(expected.landBounds(), actual.landBounds());
		assertEquals(expected.samplingBounds(), actual.samplingBounds());
		assertEquals(expected.coarseSpacing(), actual.coarseSpacing());
		assertEquals(expected.refinementSpacing(), actual.refinementSpacing());
		assertEquals(expected.oceanGuardCells(), actual.oceanGuardCells());
		assertArrayEquals(expected.coarseLandMask(), actual.coarseLandMask());
		assertArrayEquals(expected.coastline(), actual.coastline());
		assertArrayEquals(expected.outletBoundary(), actual.outletBoundary());
		assertEquals(expected.contentHash(), actual.contentHash());
	}

	private record Observed(HydrologyDomainDescriptor domain, int calls, List<IslandDomainResolver.Progress> progress) {
	}
}
