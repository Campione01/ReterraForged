package raccoonman.reterraforged.world.worldgen.hydrology.domain;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.List;
import java.util.function.BiPredicate;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKind;

class CanonicalLandmassResolverTest {
	private static final IslandDomainFingerprint FINGERPRINT = new IslandDomainFingerprint("1".repeat(64));

	@Test
	void anOlderWorldStillConsultsItsRefusedLandAfterClearingTopology() {
		var old = new CanonicalLandmassResolver.SharedCache(42, FINGERPRINT, WorldRules.SLOPE_COVER);
		var current = new CanonicalLandmassResolver.SharedCache(42, FINGERPRINT, WorldRules.LARGE_LANDMASSES);
		var recorded = CanonicalLandmassResolver.Limits.BEFORE_LARGE_LANDMASSES;
		assertEquals(recorded, old.limits());
		assertEquals(CanonicalLandmassResolver.Limits.PRODUCTION, current.limits());
		assertTrue(old.limits().maxFineRegionNodes() < current.limits().maxFineRegionNodes());
		var patch = RefusedLand.Patch.of(RefusedLand.Grid.FINE, recorded,
			CanonicalLandmassResolver.IncompleteReason.CLASSIFIED_NODES, new long[] {0});
		old.refused().add(patch);
		old.clear();
		var request = request(terrain(CanonicalLandmassResolverTest::squares, true), 0, 0);
		var scope = old.resolver().scope(request, old);
		assertEquals(recorded, assertThrows(FineDiscoveryLimitException.class, () -> scope.ownershipAt(0, 0)).limits());
		assertTrue(current.resolver().scope(request, current).ownershipAt(0, 0).isPresent());
	}

	@Test
	void externalQueriesAndResolutionShareOneBoundedRawSampleSnapshot() {
		var calls = new AtomicInteger();
		TerrainSurfaceSampler terrain = (x, z, output) -> {
			calls.incrementAndGet();
			output.set(-0.0F, 0.125F, 0.5F, 0.25F, -7, 11);
		};
		var scope = new CanonicalLandmassResolver().scope(new IslandDomainResolver.Request(1L, FINGERPRINT, 33, -17,
			terrain, () -> false, ignored -> {}));
		var first = new TerrainSurfaceSampler.Sample();
		scope.sample(33, -17, first);
		assertSame(CanonicalLandmassResolver.NotLand.INSTANCE, scope.resolveDetailed(33, -17));
		first.set(1, 1, 1, 1, 1, 1);
		var second = new TerrainSurfaceSampler.Sample();
		scope.sample(33, -17, second);
		assertEquals(1, calls.get());
		assertEquals(Float.floatToRawIntBits(-0.0F), Float.floatToRawIntBits(second.continentEdge()));
		assertEquals(Float.floatToRawIntBits(0.125F), Float.floatToRawIntBits(second.height()));
		assertEquals(Float.floatToRawIntBits(0.5F), Float.floatToRawIntBits(second.shallowOcean()));
		assertEquals(Float.floatToRawIntBits(0.25F), Float.floatToRawIntBits(second.water()));
		assertEquals(-7, second.continentCellX());
		assertEquals(11, second.continentCellZ());
	}

	@Test
	void subResolutionNeckKeepsBothIdentitiesAndStopsAttachmentAt64RawSteps() {
		for (boolean sameContinent : new boolean[] {true, false}) {
			TerrainSurfaceSampler terrain = terrain((x, z) -> squares(x, z) || x >= 49 && x <= 207 && z == 8, sameContinent);
			var resolver = new CanonicalLandmassResolver();
			var a = resolve(resolver, terrain, 0, 0);
			var b = resolve(resolver, terrain, 256, 0);
			assertNotEquals(a.id(), b.id());
			assertArrayEquals(new long[] {HydrologyDomainDescriptor.pack(0, 0)}, a.coarseLandMask());
			assertArrayEquals(new long[] {HydrologyDomainDescriptor.pack(1, 0)}, b.coarseLandMask());
			for (int x = 49; x <= 207; x++) {
				var result = resolver.resolveDetailed(request(terrain, x, 8));
				// The first LAND donors lie eight lateral steps into the 16-grid rows of the two squares.
				if (x <= 104 || x >= 152) {
					var owner = assertInstanceOf(CanonicalLandmassResolver.Owned.class, result).descriptor();
					assertEquals(x <= 104 ? a.id() : b.id(), owner.id(), "64-step bridge projection x=" + x);
				} else {
					assertNull(assertInstanceOf(CanonicalLandmassResolver.Unowned.class, result).closed(), "no LAND donor within 64 at x=" + x);
				}
			}
			assertDescriptor(b, resolve(resolver, terrain, 256, 0));
			assertDescriptor(a, resolve(resolver, terrain, 0, 0));
		}
	}

	@Test
	void visibleNeckAndDetourAreSymmetricAndIgnoreContinentKeys() {
		for (boolean sameContinent : new boolean[] {true, false}) {
			for (int bridgeZ : new int[] {0, 32}) {
				TerrainSurfaceSampler terrain = terrain((x, z) -> squares(x, z)
					|| x >= 49 && x <= 207 && z >= bridgeZ && z <= bridgeZ + 16, sameContinent);
				var resolver = new CanonicalLandmassResolver();
				var right = resolve(resolver, terrain, 256, 0);
				var left = resolve(resolver, terrain, 0, 0);
				assertDescriptor(left, right);
				assertArrayEquals(new long[] {HydrologyDomainDescriptor.pack(0, 0), HydrologyDomainDescriptor.pack(1, 0)}, left.coarseLandMask());
				assertEquals(left.id(), resolve(resolver, terrain, 128, bridgeZ + 8).id());
			}
		}
	}

	@Test
	void diagonallyJoinedFineLandNowAllowsAVerifiedDiagonalCoarseEdge() {
		var terrain = terrain((x, z) -> x >= -32 && x <= 288 && z >= -32 && z <= 288 && Math.abs(x - z) <= 16, true);
		var resolver = new CanonicalLandmassResolver();
		var a = resolve(resolver, terrain, 0, 0);
		var b = resolve(resolver, terrain, 256, 256);
		assertDescriptor(a, b);
		assertEquals(2, a.coarseLandMask().length);
		assertEquals(a.id(), resolve(resolver, terrain, 128, 128).id());
	}

	@Test
	void canonicalRankIsSignedEvenWhenStorageOrderIsNot() {
		var terrain = terrain((x, z) -> x >= -16 && x <= 16 && z >= -272 && z <= 16, false);
		var resolver = new CanonicalLandmassResolver();
		var top = resolve(resolver, terrain, 0, -256);
		var bottom = resolve(resolver, terrain, 0, 0);
		assertDescriptor(top, bottom);
		assertEquals(0, top.canonicalAnchorX());
		assertEquals(-256, top.canonicalAnchorZ());
		assertEquals(HydrologyDomainDescriptor.pack(0, 0), top.coarseLandMask()[0]);
	}

	@Test
	void anExactSeaRequestDoesNotBecomeLandBySnapping() {
		var calls = new AtomicInteger();
		var terrain = terrain((x, z) -> { calls.incrementAndGet(); return x == 0 && z == 0; }, true);
		var result = new CanonicalLandmassResolver().resolveContaining(request(terrain, 1, 1));
		assertTrue(result.isEmpty());
		assertEquals(1, calls.get());
	}

	@Test
	void fixedLimitRefusalDoesNotContainTheRequestAnchorOrPartialExtent() {
		var terrain = terrain((x, z) -> x >= -16 && x <= 1296 && Math.abs(z) <= 16, true);
		var limits = new CanonicalLandmassResolver.Limits(1000, 512);
		var resolver = new CanonicalLandmassResolver(limits);
		var left = assertThrows(LandmassLimitException.class, () -> resolve(resolver, terrain, 0, 0));
		var right = assertThrows(LandmassLimitException.class, () -> resolve(resolver, terrain, 1280, 0));
		assertEquals(left.getMessage(), right.getMessage());
		assertEquals(limits, left.limits());
		assertEquals(limits, right.limits());
		assertEquals(left.getMessage(), assertThrows(LandmassLimitException.class, () -> resolve(resolver, terrain, 624, 0)).getMessage());
		assertEquals(left.getMessage(), assertThrows(LandmassLimitException.class, () -> resolve(resolver, terrain, 1200, 0)).getMessage());
	}

	@Test
	void cancellationAndStateAreLocalToEachResolve() {
		var calls = new AtomicInteger();
		var source = terrain((x, z) -> Math.abs(x) <= 512 && Math.abs(z) <= 512, true);
		TerrainSurfaceSampler terrain = (x, z, out) -> { calls.incrementAndGet(); source.sample(x, z, out); };
		var resolver = new CanonicalLandmassResolver();
		var cancelled = new IslandDomainResolver.Request(42, FINGERPRINT, 0, 0, terrain, () -> calls.get() >= 5, ignored -> {});
		assertThrows(CancellationException.class, () -> resolver.resolveContaining(cancelled));
		var result = resolve(resolver, terrain, 0, 0);
		assertFalse(result.coarseLandMask().length == 0);
		assertDescriptor(result, resolve(new CanonicalLandmassResolver(), source, 256, 256));
	}

	@Test
	void ordinaryCoarseMaskIsRetainedWithTheNewRuleIdentityAndOnlyCompleteDescriptorsAreSharedWithinAScope() {
		var source = terrain((x, z) -> z == 0 && x >= 0 && x <= 512, true);
		var calls = new AtomicInteger();
		TerrainSurfaceSampler counted = (x, z, out) -> { calls.incrementAndGet(); source.sample(x, z, out); };
		var scope = new CanonicalLandmassResolver().scope(request(counted, 0, 0));
		var known = assertInstanceOf(CanonicalLandmassResolver.CoarseOwned.class, scope.classifyKnownLand(256, 0));
		assertEquals(HydrologyDomainDescriptor.pack(1, 0), known.coarseSite());
		assertTrue(calls.get() > 0, "the cold D11 query builds the complete field once");
		int classifiedCalls = calls.get();
		var first = scope.resolveContaining(0, 0).orElseThrow();
		assertEquals(classifiedCalls, calls.get(), "the complete field serves subsequent source queries without terrain");
		int completedCalls = calls.get();
		var second = scope.resolveContaining(512, 0).orElseThrow();
		assertSame(first, second);
		assertEquals(completedCalls, calls.get());
		assertNotEquals("280bedd46bd4db90d3444aba9c4ebc34", first.id().value(), "Decision10 retires the coarse-four identity namespace");
		assertNotEquals("1db2afbac6a741ecebbf798d3ab3f692", first.id().value(), "D11 retires straight-line connected-land ownership");
		assertEquals("54e1c890f31ee66941d9729975af2f7a", first.id().value());
		assertArrayEquals(new long[] {HydrologyDomainDescriptor.pack(0, 0), HydrologyDomainDescriptor.pack(1, 0), HydrologyDomainDescriptor.pack(2, 0)}, first.coarseLandMask());
		assertEquals(6, first.algorithmVersion());
		assertEquals(LandmassKind.COARSE, first.canonicalKind().orElseThrow());
		assertTrue(HydrologyDomainIntegrity.valid(first));

		var limited = new CanonicalLandmassResolver(new CanonicalLandmassResolver.Limits(4, 512)).scope(request(source, 0, 0));
		assertThrows(LandmassLimitException.class, () -> limited.resolveContaining(0, 0));
		assertThrows(LandmassLimitException.class, () -> limited.resolveContaining(512, 0), "a partial coarse scan must not enter the completed cache");
	}

	@Test
	void connectedFineLandCannotBeOwnedByAnUnreachableNearerCoarseSite() {
		var source = terrain((x, z) -> x == 0 && z == 0 || x == 256 && z == 0 || z == 16 && x >= 0 && x <= 192, true);
		var scope = new CanonicalLandmassResolver().scope(request(source, 0, 0));
		var classification = assertInstanceOf(CanonicalLandmassResolver.CoarseOwned.class, scope.classifyKnownLand(192, 16));
		assertEquals(HydrologyDomainDescriptor.pack(0, 0), classification.coarseSite(), "only (0,0) reaches the query through LAND");
		assertNull(classification.attachedClosedIslet());
		assertDescriptor(scope.resolveContaining(0, 0).orElseThrow(), scope.resolveContaining(192, 16).orElseThrow());
		assertNotEquals(scope.resolveContaining(256, 0).orElseThrow().id(), scope.resolveContaining(192, 16).orElseThrow().id());
	}

	@Test
	void case29AnalogOwnsTheForeignPointFromReachableAAndObservesIsolatedBWithoutAssigningIt() {
		var terrain = terrain((x, z) -> x == -2560 && z == 1024 || z == 992 && x >= -2432 && x <= -2304
			|| x == -2304 && z >= 992 && z <= 1024, true);
		var cache = new CanonicalLandmassResolver.SharedCache(42, FINGERPRINT);
		var scope = new CanonicalLandmassResolver().scope(request(terrain, -2432, 992), cache);
		var field = scope.ownershipAt(-2432, 992).orElseThrow();
		int at = field.region().indexOfFine(-2432 / 16, 992 / 16);
		assertEquals(10, field.region().distanceStepsAtNode(at));
		assertEquals(HydrologyDomainDescriptor.pack(-9, 4), field.region().coarseSource(field.region().sourceOrdinalAtNode(at)));
		assertEquals(-2304, field.ownerAtNode(at).canonicalAnchorX());
		assertSame(field.ownerAtNode(at), field.ownerAtFine(-2432 / 16, 992 / 16));
		assertEquals(1, field.coarseObservations().sample(-10, 4), "raw observations retain isolated B as LAND");
		assertEquals(1, field.region().coarseSourceCount(), "B is not a source in A's connected region");
		assertEquals(HydrologyDomainDescriptor.pack(-10, 4), new NearestCoarseLand(256, terrain, () -> false).nearest(-2432, 992),
			"the Euclidean counterfactual still chooses B; only land ownership changed");
		assertEquals(ArtifactKind.DOMAIN, field.key().kind());
		assertEquals(GeodesicOwnership.RULE_VERSION, field.key().semanticVersion());
		var b = scope.ownershipAt(-2560, 1024).orElseThrow();
		assertEquals(1, b.region().nodeCount());
		assertNotEquals(field.ownerAtNode(at).id(), b.ownerAtNode(0).id());
		assertEquals(2, cache.geodesicStats().buildCount());
		assertEquals(2, cache.ownerships().size());
	}

	@Test
	void geodesicTiesAndSourceGroupsRoundTripWithoutWorldSamplingAndHashEveryObservation() {
		var terrain = terrain((x, z) -> z == 16 && x >= 0 && x <= 512 || z == 0 && (x == 0 || x == 512), true);
		var scope = new CanonicalLandmassResolver().scope(request(terrain, 256, 16));
		var field = scope.ownershipAt(256, 16).orElseThrow();
		assertEquals(2, field.ownerCount(), "the connected fine detour has no intervening coarse node");
		assertEquals(0, field.ownerAtFine(16, 1).canonicalAnchorX(), "equal geodesic distance uses signed source rank");
		assertEquals(0, field.sourceOwnerOrdinal(0));
		assertEquals(1, field.sourceOwnerOrdinal(1));
		var memory = new AtomicLong();
		var restored = GeodesicOwnership.restore(42, FINGERPRINT, field.region(), field.owners(), field::sourceOwnerOrdinal, null,
			field.coarseObservations(), value -> memory.accumulateAndGet(value, Math::max));
		assertEquals(field.key(), restored.key());
		assertTrue(memory.get() >= restored.retainedBytes());
		assertThrows(IllegalArgumentException.class, () -> GeodesicOwnership.restore(42, FINGERPRINT, field.region(), field.owners(), i -> 0, null,
			field.coarseObservations(), ignored -> {}));
		var observations = field.coarseObservations();
		long[] words = new long[observations.wordCount()];
		for (int i = 0; i < words.length; i++) words[i] = observations.word(i);
		words[0] ^= 1L;
		var changed = CoarseLandObservations.restore(observations.minX(), observations.minZ(), observations.width(), observations.height(), words);
		var another = GeodesicOwnership.restore(42, FINGERPRINT, field.region(), field.owners(), field::sourceOwnerOrdinal, null, changed, ignored -> {});
		assertNotEquals(field.key(), another.key(), "raw observations are part of the full content key");
		assertEquals(-1, observations.sample(observations.minX() - 1, observations.minZ()));
		words[words.length - 1] |= Long.MIN_VALUE;
		assertThrows(IllegalArgumentException.class,
			() -> CoarseLandObservations.restore(observations.minX(), observations.minZ(), observations.width(), observations.height(), words));

		var cache = new CanonicalLandmassResolver.SharedCache(42, FINGERPRINT);
		cache.remember(restored);
		TerrainSurfaceSampler forbidden = (x, z, value) -> { throw new AssertionError("Restored field must not sample terrain"); };
		var loaded = new CanonicalLandmassResolver().scope(request(forbidden, 256, 16), cache);
		assertEquals(field.ownerAtFine(16, 1).id(), loaded.resolveContaining(256, 16).orElseThrow().id());
		assertSame(cache.ownerships().getFirst(), loaded.ownershipAt(256, 16).orElseThrow());
		assertEquals(0, cache.geodesicStats().buildCount());
		assertEquals(0, cache.geodesicStats().samples());
		assertThrows(UnsupportedOperationException.class, () -> loaded.ownershipAt(256, 16).orElseThrow().owners().clear());
		assertThrows(IllegalArgumentException.class, () -> new CanonicalLandmassResolver().scope(
			IslandDomainResolver.Request.create(43, FINGERPRINT, 0, 0, terrain), cache));
	}

	@Test
	void separateCallerScopesBuildOneSharedFieldAndKeepNoPerCallSampler() throws Exception {
		var calls = new AtomicInteger();
		var source = terrain((x, z) -> z == 0 && x >= 0 && x <= 512, true);
		TerrainSurfaceSampler counted = (x, z, value) -> { calls.incrementAndGet(); source.sample(x, z, value); };
		var cache = new CanonicalLandmassResolver.SharedCache(42, FINGERPRINT);
		var resolver = new CanonicalLandmassResolver();
		try (var callers = Executors.newFixedThreadPool(2)) {
			var first = callers.submit(() -> resolver.scope(request(counted, 0, 0), cache).ownershipAt(0, 0).orElseThrow());
			var second = callers.submit(() -> resolver.scope(request(counted, 512, 0), cache).ownershipAt(512, 0).orElseThrow());
			assertSame(TestDeadlines.get(first, 10, TimeUnit.SECONDS), TestDeadlines.get(second, 10, TimeUnit.SECONDS));
		}
		assertEquals(1, cache.geodesicStats().buildCount());
		assertEquals(1, cache.stats().ownershipBuildCount());
		int completed = calls.get();
		assertEquals(cache.ownerships().getFirst().key(), resolver.scope(request(counted, 256, 0), cache).ownershipAt(256, 0).orElseThrow().key());
		assertEquals(completed, calls.get());
		for (var field : cache.getClass().getDeclaredFields()) {
			assertFalse(TerrainSurfaceSampler.class.isAssignableFrom(field.getType()) || java.util.function.BooleanSupplier.class.isAssignableFrom(field.getType())
				|| java.util.function.LongConsumer.class.isAssignableFrom(field.getType()));
		}
		cache.clear();
		assertEquals(List.of(), cache.ownerships());
		assertTrue(cache.retainedBytes() < 4096);
		assertEquals(1, cache.geodesicStats().buildCount(), "clear drops data, not cumulative cost counters");
	}

	@Test
	void nextIslandChargesTheAllocatedRefusalTablesExactlyOnce() {
		var resolver = new CanonicalLandmassResolver();
		var request = request(terrain((x, z) -> x == 0 && z == 0, true), 0, 0);
		var baseline = new ArrayList<Long>();
		var clean = new CanonicalLandmassResolver.SharedCache(42, FINGERPRINT);
		var expected = resolver.scope(request, clean, baseline::add).ownershipAt(0, 0).orElseThrow();
		assertFalse(baseline.isEmpty());

		var cache = new CanonicalLandmassResolver.SharedCache(42, FINGERPRINT);
		var limits = CanonicalLandmassResolver.Limits.PRODUCTION;
		var refused = cache.refused();
		long empty = cache.retainedBytes();
		var fresh = RefusedLand.Patch.of(RefusedLand.Grid.COARSE, limits, null, new long[] {-1L});
		assertTrue(refused.add(fresh));
		assertEquals(496, refused.retainedBytes());
		assertEquals(1_104, refused.bytes());
		assertEquals(1_104 - 64, cache.retainedBytes() - empty);

		long[] nodes = new long[25];
		for (int i = 0; i < nodes.length; i++) nodes[i] = HydrologyDomainDescriptor.pack(16 * i, 64);
		var grown = RefusedLand.Patch.of(RefusedLand.Grid.COARSE, limits, null, nodes);
		var imported = RefusedLand.Patch.ofBuckets(RefusedLand.Grid.COARSE, limits, null,
			new long[] {HydrologyDomainDescriptor.pack(0, 8)}, new long[][] {{1, 0, 0, 0}});
		assertTrue(refused.add(grown));
		assertTrue(refused.add(imported));
		assertFalse(refused.add(imported));
		cache.clear();
		long extra = 112 + fresh.bytes() + grown.bytes() + imported.bytes();
		assertEquals(empty + extra, cache.retainedBytes());
		var observed = new ArrayList<Long>();
		var actual = resolver.scope(request, cache, observed::add).ownershipAt(0, 0).orElseThrow();
		assertEquals(expected.key(), actual.key());
		assertEquals(baseline.stream().map(bytes -> bytes + extra).toList(), observed);
	}

	@Test
	void aCachedRegionStillRunsTheProvedCoarseWorldLimitGuard() {
		var terrain = terrain((x, z) -> z == 0 && x >= 0 && x <= 1280, true);
		var cache = new CanonicalLandmassResolver.SharedCache(42, FINGERPRINT);
		new CanonicalLandmassResolver().scope(request(terrain, 0, 0), cache).ownershipAt(0, 0).orElseThrow();
		var limited = new CanonicalLandmassResolver(new CanonicalLandmassResolver.Limits(1000, 512));
		var scope = limited.scope(request(terrain, 624, 0), cache);
		assertThrows(LandmassLimitException.class, () -> scope.resolveContaining(624, 0));
		assertEquals(1, cache.geodesicStats().buildCount());
	}

	/**
	 * Review B m5: decision 10's coarse-edge window is 768 blocks. A detour whose far row lies exactly 768 blocks from both
	 * sites joins them into one landmass; one 16-grid row farther, it no longer does. A window moved by eight blocks or more
	 * in either direction changes one of the two answers (seven or fewer is not observable on the 16-block grid).
	 */
	@Test
	void theCoarseEdgeWindowIsExactly768Blocks() {
		for (int row : new int[] {768, 784}) {
			var terrain = terrain((x, z) -> z == 0 && (x >= 0 && x <= 16 || x >= 240 && x <= 256)
				|| (x == 16 || x == 240) && z >= 0 && z <= row || z == row && x >= 16 && x <= 240, true);
			var resolver = new CanonicalLandmassResolver();
			var left = resolve(resolver, terrain, 0, 0);
			var right = resolve(resolver, terrain, 256, 0);
			if (row == 768) assertEquals(left.id(), right.id(), "a detour at the window's edge connects");
			else assertNotEquals(left.id(), right.id(), "a detour one row beyond the window does not");
		}
	}

	/**
	 * Review B m3: a raw islet without any 16-grid LAND refuses at exactly 400,000 blocks and is unowned at 399,999. Fifteen
	 * rows clear of the 16-grid (z 1..15, x 0..26,665) plus a stub on row 0 that avoids every aligned block.
	 */
	@Test
	void aRawIsletWithoutFixedAnchorRefusesFromExactlyTheAreaThreshold() {
		for (int stub : new int[] {10, 9}) {
			int last = stub;
			var terrain = terrain((x, z) -> z >= 1 && z <= 15 && x >= 0 && x < 26_666 || z == 0 && x >= 1 && x <= last, true);
			var result = new CanonicalLandmassResolver().scope(request(terrain, 5, 5)).resolveDetailed(5, 5);
			if (stub == 10) {
				assertEquals(CanonicalLandmassResolver.IncompleteReason.RAW_ISLET_WITHOUT_FIXED_ANCHOR,
					assertInstanceOf(CanonicalLandmassResolver.Incomplete.class, result).reason(), "400,000 raw blocks");
			} else {
				assertNull(assertInstanceOf(CanonicalLandmassResolver.Unowned.class, result).closed(), "399,999 raw blocks");
			}
		}
	}

	/**
	 * The two ends would break a pointwise coarse tie in opposite directions. Both ends and their midpoint share the
	 * independent islet's signed-minimum fine anchor.
	 */
	@Test
	void detachedIsletWithTiedCoarseSitesKeepsItsOwnSignedMinimumAnchor() {
		for (int side : new int[] {1, -1}) {
			var terrain = terrain((x, z) -> Math.abs(x) <= 16 && Math.abs(z) <= 16 || Math.abs(x - 256) <= 16 && Math.abs(z) <= 16
				|| x >= 112 && x <= 144 && Math.abs(z - side * 400) <= 4, true);
			var resolver = new CanonicalLandmassResolver();
			var lower = resolve(resolver, terrain, 0, 0);
			var higher = resolve(resolver, terrain, 256, 0);
			assertNotEquals(lower.id(), higher.id());
			var islet = resolve(resolver, terrain, 128, side * 400);
			assertEquals(LandmassKind.FINE_ONLY, islet.canonicalKind().orElseThrow());
			assertEquals(112, islet.canonicalAnchorX());
			assertEquals(side * 400, islet.canonicalAnchorZ());
			assertNotEquals(lower.id(), islet.id());
			assertNotEquals(higher.id(), islet.id());
			assertDescriptor(islet, resolve(resolver, terrain, 112, side * 400));
			assertDescriptor(islet, resolve(resolver, terrain, 144, side * 400));
		}
	}

	@Test
	void aTruncatedNeighborFloodCannotDecideAnotherColumnsFarWitness() {
		var land = terrain((x, z) -> z == 1 && x >= 0 && x <= 400 || x == 400 && z == 0, true);
		var resolver = new CanonicalLandmassResolver(new CanonicalLandmassResolver.Limits(4096, 256));
		var scope = resolver.scope(request(land, 151, 1));
		SubgridLandSearch.OwnedSite owner = (x, z) -> x == 400 && z == 0;
		var expected = new CanonicalLandmassResolver.UnattachedWitness(400, 0, false);
		assertEquals(expected, scope.witnessForKnownLand(276, 1, owner));
		assertEquals(CanonicalLandmassResolver.IncompleteReason.EXTENT,
			assertThrows(FineDiscoveryLimitException.class, () -> scope.witnessForKnownLand(151, 1, owner)).reason());
		assertTrue(scope.cache().refused().find(RefusedLand.Grid.RAW, new CanonicalLandmassResolver.Limits(4096, 256), 276, 1) != null);
		assertEquals(expected, scope.witnessForKnownLand(276, 1, owner));
	}

	private static boolean squares(int x, int z) {
		return x >= -48 && x <= 48 && z >= -48 && z <= 48 || x >= 208 && x <= 304 && z >= -48 && z <= 48;
	}

	private static TerrainSurfaceSampler terrain(BiPredicate<Integer, Integer> land, boolean sameContinent) {
		return (x, z, out) -> {
			boolean onLand = land.test(x, z);
			out.set(onLand ? 1 : 0, onLand ? .75F : .25F, .25F, .5F, sameContinent || x < 128 ? -1 : 1, -1);
		};
	}

	private static IslandDomainResolver.Request request(TerrainSurfaceSampler terrain, int x, int z) {
		return IslandDomainResolver.Request.create(42, FINGERPRINT, x, z, terrain);
	}

	private static HydrologyDomainDescriptor resolve(CanonicalLandmassResolver resolver, TerrainSurfaceSampler terrain, int x, int z) {
		return resolver.resolveContaining(request(terrain, x, z)).orElseThrow();
	}

	private static void assertDescriptor(HydrologyDomainDescriptor expected, HydrologyDomainDescriptor actual) {
		assertEquals(expected.id(), actual.id());
		assertEquals(expected.contentHash(), actual.contentHash());
		assertEquals(expected.landBounds(), actual.landBounds());
		assertEquals(expected.samplingBounds(), actual.samplingBounds());
		assertEquals(expected.canonicalAnchorX(), actual.canonicalAnchorX());
		assertEquals(expected.canonicalAnchorZ(), actual.canonicalAnchorZ());
		assertArrayEquals(expected.coarseLandMask(), actual.coarseLandMask());
	}
}
