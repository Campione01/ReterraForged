package raccoonman.reterraforged.world.worldgen.hydrology.domain;

import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor.pack;

import java.io.IOException;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.DomainArtifactSerializer;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver.FineOwned;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver.Incomplete;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver.IncompleteReason;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver.NotLand;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver.Owned;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver.Unowned;

class FineOnlyDomainTest {
	private static final IslandDomainFingerprint FINGERPRINT = new IslandDomainFingerprint("1".repeat(64));
	private static final int FIRST = -8000;

	@Test
	void far1562And1563SampleIslandsAreFineOnlyFromEveryStart() {
		for (int count : new int[] {1562, 1563}) {
			int last = FIRST + (count - 1) * 16;
			var source = farStrip(count);
			HydrologyDomainDescriptor reference = null;
			for (int z : new int[] {FIRST, last, -16, 0, 16}) {
				var resolver = new CanonicalLandmassResolver();
				var result = resolver.resolveDetailed(request(source, 16, z));
				var descriptor = assertInstanceOf(Owned.class, result).descriptor();
				assertEquals(LandmassKind.FINE_ONLY, descriptor.canonicalKind().orElseThrow());
				assertEquals(count, descriptor.coarseLandMask().length);
				assertEquals(new HydrologyBounds(16, FIRST, 16, last), descriptor.landBounds());
				assertEquals(new HydrologyBounds(-16, FIRST - 32, 48, last + 32), descriptor.samplingBounds());
				assertEquals(16, descriptor.canonicalAnchorX());
				assertEquals(FIRST, descriptor.canonicalAnchorZ());
				assertTrue(HydrologyDomainIntegrity.valid(descriptor));
				if (reference == null) reference = descriptor;
				else sameDescriptor(reference, descriptor);
			}
		}
	}

	@Test
	void signedCanonicalAnchorAndNaturalMaskOrderSurviveExistingSerializerRoundTrip() throws IOException {
		var resolver = new CanonicalLandmassResolver();
		var source = farStrip(1563);
		var scope = resolver.scope(request(source, 16, 0));
		var fine = assertInstanceOf(FineOwned.class, scope.classifyKnownLand(16, 0));
		assertEquals(400_128L, fine.closed().areaBlocksSquared());
		assertEquals(pack(1, FIRST / 16), fine.closed().nodes()[0], "closed-component rank is signed x,z");
		var descriptor = assertInstanceOf(Owned.class, scope.resolveDetailed(16, 0)).descriptor();
		assertEquals(pack(1, 0), descriptor.coarseLandMask()[0], "descriptor storage stays naturally sorted packed longs");
		assertEquals(LandmassKind.FINE_ONLY.identityVersion(), descriptor.algorithmVersion());
		assertEquals(16, descriptor.coarseSpacing());
		assertEquals(16, descriptor.refinementSpacing());
		assertEquals(2, descriptor.oceanGuardCells());
		assertEquals(HydrologyDomainId.create(42, FINGERPRINT, 16, FIRST, 7), descriptor.id());
		assertNotEquals(HydrologyDomainId.create(42, FINGERPRINT, 16, FIRST, 4), descriptor.id());
		assertNotEquals(HydrologyDomainId.create(42, FINGERPRINT, 16, FIRST, LandmassKind.COARSE.identityVersion()), descriptor.id());
		var serializer = new DomainArtifactSerializer();
		var restored = serializer.deserialize(serializer.serialize(descriptor));
		sameDescriptor(descriptor, restored);
		assertEquals(LandmassKind.FINE_ONLY, restored.canonicalKind().orElseThrow());
	}

	@Test
	void oneNearIsletKeepsOneOwnerAcrossThePointwiseVoronoiBoundary() {
		var source = terrain((x, z) -> z == 0 && (x == 0 || x == 512) || z == 16 && x >= 160 && x <= 384);
		var scope = new CanonicalLandmassResolver().scope(request(source, 0, 0));
		var leftCoarse = scope.resolveContaining(0, 0).orElseThrow();
		var rightCoarse = scope.resolveContaining(512, 0).orElseThrow();
		assertNotEquals(leftCoarse.id(), rightCoarse.id());
		var nearest = new NearestCoarseLand(256, source, () -> false);
		assertEquals(pack(0, 0), nearest.nearest(160, 16));
		assertEquals(pack(2, 0), nearest.nearest(384, 16));
		var islet = scope.resolveContaining(160, 16).orElseThrow();
		assertEquals(LandmassKind.FINE_ONLY, islet.canonicalKind().orElseThrow());
		assertNotEquals(leftCoarse.id(), islet.id());
		assertNotEquals(rightCoarse.id(), islet.id());
		for (int x : new int[] {160, 176, 256, 368, 384}) {
			var owner = assertInstanceOf(FineOwned.class, scope.classifyKnownLand(x, 16));
			assertEquals(15, owner.closed().nodeCount());
			assertTrue(owner.closed().nearestMatch().isEmpty());
			sameDescriptor(islet, scope.resolveContaining(x, 16).orElseThrow());
		}
		assertArrayEquals(new long[] {pack(0, 0)}, leftCoarse.coarseLandMask());
		assertArrayEquals(new long[] {pack(2, 0)}, rightCoarse.coarseLandMask());
	}

	@Test
	void aDetachedIsletsIdentityDoesNotChangeAcross768Blocks() {
		var source = terrain((x, z) -> x == 0 && z == 0 || z == 16 && x >= 752 && x <= 1024);
		var scope = new CanonicalLandmassResolver().scope(request(source, 0, 0));
		var mainland = scope.resolveContaining(0, 0).orElseThrow();
		var islet = scope.resolveContaining(752, 16).orElseThrow();
		assertNotEquals(mainland.id(), islet.id());
		assertTrue(NearestCoarseLand.within(pack(0, 0), 256, 752, 16, 768));
		assertFalse(NearestCoarseLand.within(pack(0, 0), 256, 1024, 16, 768));
		for (int x : new int[] {752, 768, 896, 1024}) {
			var owner = assertInstanceOf(FineOwned.class, scope.classifyKnownLand(x, 16));
			assertEquals(18, owner.closed().nodeCount());
			assertTrue(owner.closed().nearestMatch().isEmpty());
			sameDescriptor(islet, scope.resolveContaining(x, 16).orElseThrow());
		}
	}

	@Test
	void aSeaRepresentativeDoesNotBorrowADisconnectedLandCorner() {
		var corners = terrain((x, z) -> x == 24 && z == -8 || x == 16 && z == 0 || x == 32 && z == -16);
		var resolver = new CanonicalLandmassResolver();
		var unattached = assertInstanceOf(Unowned.class, resolver.resolveDetailed(request(corners, 24, -8)));
		assertNull(unattached.closed(), "the diagonal LAND corners have no four-neighbour path from this raw point");
		assertEquals(NotLand.INSTANCE, resolver.resolveDetailed(request(corners, 24, -7)));

		var raw = terrain((x, z) -> x == 0 && z == 0 || z == 8 && (x == 752 || x == 900));
		var near = assertInstanceOf(Unowned.class, resolver.resolveDetailed(request(raw, 752, 8)));
		assertNull(near.closed(), "D12 does not cross water even inside the old 768-block fallback");
		var far = assertInstanceOf(Unowned.class, resolver.resolveDetailed(request(raw, 900, 8)));
		assertNull(far.closed(), "raw sub-resolution LAND has no invented closed component");
		assertTrue(resolver.resolveContaining(request(raw, 900, 8)).isEmpty());
	}

	@Test
	void anUnrepresentedShoreInheritsTheSameDescriptorFromTheReachedAlignedSample() {
		var source = terrain((x, z) -> z == 0 && x >= 0 && x <= 16 || x == 16 && z >= 0 && z <= 10
			|| z == 10 && x >= 16 && x <= 40 || x == 48 && z == 16);
		var resolver = new CanonicalLandmassResolver();
		var scope = resolver.scope(request(source, 40, 10));
		assertEquals(new CanonicalLandmassResolver.LandProjection(16, 0, 34), scope.projectKnownLand(40, 10));
		var a = scope.resolveContaining(40, 10).orElseThrow();
		sameDescriptor(a, resolver.resolveContaining(request(source, 0, 0)).orElseThrow());
		assertEquals(new CanonicalLandmassResolver.LandProjection(16, 0, 0), scope.projectKnownLand(16, 6));
	}

	@Test
	void aWholeRawOnlyComponentCannotInventAFixedGridFineOnlyIdentity() {
		var small = terrain((x, z) -> x >= 1 && x <= 112 && z >= 1 && z <= 96 && (x % 16 != 0 || z % 16 != 0));
		var resolver = new CanonicalLandmassResolver();
		assertInstanceOf(Unowned.class, resolver.resolveDetailed(request(small, 1, 1)));
		assertInstanceOf(Unowned.class, resolver.resolveDetailed(request(small, 111, 95)));

		// 640*640 raw LAND positions minus 1600 aligned holes: no anchor at either coarse or fine resolution.
		var large = terrain((x, z) -> x >= 1 && x <= 640 && z >= 1 && z <= 640 && (x % 16 != 0 || z % 16 != 0));
		var scope = resolver.scope(request(large, 1, 1));
		for (int coordinate : new int[] {1, 639}) {
			assertEquals(new Incomplete(IncompleteReason.RAW_ISLET_WITHOUT_FIXED_ANCHOR), scope.resolveDetailed(coordinate, coordinate));
		}
		assertTrue(scope.cache().ownerships().isEmpty(), "a raw-only component must not publish a counterfeit 16-grid geometry");
	}

	@Test
	void anOverLimitConnectionDoesNotBecomeAClosedIsletOrAnAttachment() {
		var terrain = terrain((x, z) -> x == 0 && z == 0 || z == 1 && x >= 0 && x <= 64 || x == 200 && z == 17);
		var scope = new CanonicalLandmassResolver().scope(request(terrain, 0, 0));
		var miss = new AtomicReference<CanonicalLandmassResolver.SubgridMiss>();
		assertEquals(new CanonicalLandmassResolver.LandProjection(0, 0, 64), scope.projectKnownLand(63, 1, miss::set));
		assertNull(miss.get());
		assertNull(scope.projectKnownLand(64, 1, miss::set));
		assertEquals(CanonicalLandmassResolver.SubgridMiss.CONNECTED_BEYOND_LIMIT, miss.get());
		assertNull(scope.projectKnownLand(200, 17, miss::set));
		assertEquals(CanonicalLandmassResolver.SubgridMiss.CLOSED_UNOWNED, miss.get());
	}

	@Test
	void fineWorkLimitsAreExplicitIncompleteSessionOutcomesNotWorldSizeRefusals() {
		var source = terrain((x, z) -> x == 16 && z >= -64 && z <= 64);
		var limits = new CanonicalLandmassResolver.Limits(4, 256);
		var resolver = new CanonicalLandmassResolver(limits);
		var scope = resolver.scope(request(source, 16, -64));
		for (int z : new int[] {-64, 64, -64}) {
			assertEquals(new Incomplete(IncompleteReason.CLASSIFIED_NODES), scope.classifyKnownLand(16, z));
			assertEquals(new Incomplete(IncompleteReason.CLASSIFIED_NODES), scope.resolveDetailed(16, z));
			var failed = assertThrows(FineDiscoveryLimitException.class, () -> scope.resolveContaining(16, z));
			assertEquals(IncompleteReason.CLASSIFIED_NODES, failed.reason());
			assertEquals(limits, failed.limits());
			assertEquals(16, failed.x());
			assertEquals(z, failed.z());
			assertFalse(LandmassLimitException.class.isInstance(failed));
			assertEquals("Fine land classification is incomplete (CLASSIFIED_NODES) at 16, " + z, failed.getMessage());
		}
		assertTrue(scope.cache().ownerships().isEmpty());
		assertEquals(0, scope.cache().geodesicStats().buildCount());
		var complete = assertInstanceOf(Owned.class, new CanonicalLandmassResolver().resolveDetailed(request(source, 16, -64)),
			"a larger work allowance can close this small component; the partial scan never established too-large");
		assertEquals(LandmassKind.FINE_ONLY, complete.descriptor().canonicalKind().orElseThrow());
		assertEquals(9, complete.descriptor().coarseLandMask().length);
	}

	@Test
	void crossingTheFormerAreaThresholdBeforeClosureCannotCreateAnIdentity() {
		var source = terrain((x, z) -> x == 16 && z >= -32000 && z <= 0);
		var resolver = new CanonicalLandmassResolver(new CanonicalLandmassResolver.Limits(100_000, 25_600));
		for (int z : new int[] {-32000, 0}) {
			assertEquals(new Incomplete(IncompleteReason.EXTENT), resolver.resolveDetailed(request(source, 16, z)));
			assertThrows(FineDiscoveryLimitException.class, () -> resolver.resolveContaining(request(source, 16, z)));
		}
	}

	@Test
	void completeFineLandWithAnUnrepresentableGuardIsNotSilentlyClipped() {
		int last = Math.floorDiv(Integer.MAX_VALUE, 16) * 16, first = last - 1562 * 16;
		var source = terrain((x, z) -> x == 16 && z >= first && z <= last);
		var resolver = new CanonicalLandmassResolver();
		assertEquals(new Incomplete(IncompleteReason.SAMPLING_BOUNDS), resolver.resolveDetailed(request(source, 16, first)));
		var failure = assertThrows(FineDiscoveryLimitException.class, () -> resolver.resolveContaining(request(source, 16, last)));
		assertEquals(IncompleteReason.SAMPLING_BOUNDS, failure.reason());
	}

	@Test
	void kindUsesAnExplicitNamespaceNotAnInferredSpacingAndLegacySerializationStaysValid() throws IOException {
		var source = terrain((x, z) -> x == 0 && z == 0);
		var coarse = new CanonicalLandmassResolver().resolveContaining(request(source, 0, 0)).orElseThrow();
		assertEquals(LandmassKind.COARSE, coarse.canonicalKind().orElseThrow());
		var serializer = new DomainArtifactSerializer();
		sameDescriptor(coarse, serializer.deserialize(serializer.serialize(coarse)));
		for (int version : new int[] {1, 2, 3, 4, 5, 99}) {
			for (int spacing : new int[] {16, 256}) {
				var legacy = recode(coarse, version, spacing);
				assertTrue(legacy.canonicalKind().isEmpty());
				var restored = serializer.deserialize(serializer.serialize(legacy));
				assertTrue(restored.canonicalKind().isEmpty());
				sameDescriptor(legacy, restored);
			}
		}
		assertTrue(recode(coarse, 3, 16).canonicalKind().isEmpty());
		assertTrue(recode(coarse, LandmassKind.COARSE.identityVersion(), 16).canonicalKind().isEmpty());
		assertTrue(recode(coarse, LandmassKind.FINE_ONLY.identityVersion(), 256).canonicalKind().isEmpty());
	}

	@Test
	void cancelledFineDiscoveryLeavesNoPartialDescriptorAndTheSameScopeCanRetry() {
		var calls = new AtomicInteger();
		var stop = new AtomicBoolean(true);
		var source = farStrip(1563);
		TerrainSurfaceSampler counted = (x, z, out) -> { calls.incrementAndGet(); source.sample(x, z, out); };
		var request = new IslandDomainResolver.Request(42, FINGERPRINT, 16, FIRST, counted,
			() -> stop.get() && calls.get() >= 20, ignored -> {});
		var scope = new CanonicalLandmassResolver().scope(request);
		assertThrows(CancellationException.class, () -> scope.resolveDetailed(16, FIRST));
		stop.set(false);
		var completed = assertInstanceOf(Owned.class, scope.resolveDetailed(16, FIRST)).descriptor();
		assertEquals(LandmassKind.FINE_ONLY, completed.canonicalKind().orElseThrow());
		assertEquals(1563, completed.coarseLandMask().length);
		assertTrue(HydrologyDomainIntegrity.valid(completed));
	}

	@Test
	void closedIsletCanBeAdoptedWithoutAnotherFineTerrainFlood() {
		var source = terrain((x, z) -> x == 16 && z >= -16 && z <= 16);
		var closed = assertInstanceOf(FineLandComponents.ClosedIslet.class, new FineLandComponents(source, () -> false).discover(16, 0));
		var samples = new AtomicInteger();
		TerrainSurfaceSampler observationsAndCoast = (x, z, sample) -> {
			boolean observation = x % 256 == 0 && z % 256 == 0;
			boolean coast = (x == -16 || x == 0 || x == 32 || x == 48) && z >= -16 && z <= 16
				|| x == 16 && (Math.abs(z) == 32 || Math.abs(z) == 48);
			assertTrue(observation || coast, "adoption only reads the coarse observations and exterior coast at " + x + "," + z);
			samples.incrementAndGet();
			source.sample(x, z, sample);
		};
		var cache = new CanonicalLandmassResolver.SharedCache(42, FINGERPRINT);
		var scope = new CanonicalLandmassResolver().scope(request(observationsAndCoast, 16, 0), cache);
		var binding = scope.ownershipOfClosedIslet(closed);
		assertEquals(3, binding.region().nodeCount());
		assertEquals(0, binding.region().coarseSourceCount());
		assertSame(binding.region(), binding.islet().geodesicRegion());
		assertArrayEquals(closed.nodes(), binding.islet().nodes(), "the old signed-order mask contract is preserved");
		assertEquals(1, binding.ownerCount());
		assertSame(binding.isolatedOwner(), binding.ownerAtFine(1, 0));
		assertEquals(8, binding.isolatedOwner().coastline().length);
		assertEquals(8, binding.isolatedOwner().outletBoundary().length);
		assertTrue(samples.get() > 0);
		int observed = samples.get();
		assertSame(binding, scope.ownershipOfClosedIslet(binding.islet()));
		sameDescriptor(binding.isolatedOwner(), scope.resolveContaining(16, 0).orElseThrow());
		assertEquals(observed, samples.get());
		assertEquals(0, cache.geodesicStats().buildCount());
		assertEquals(0, cache.geodesicStats().samples());
	}

	@Test
	void completedFineOnlyBindingRestoresItsUnchangedIdentityAndCompleteCoarseObservations() {
		var source = farStrip(1563);
		var scope = new CanonicalLandmassResolver().scope(request(source, 16, FIRST));
		var binding = scope.ownershipAt(16, FIRST).orElseThrow();
		assertEquals(1, binding.ownerCount());
		assertSame(binding.owner(0), binding.isolatedOwner());
		assertEquals(LandmassKind.FINE_ONLY.identityVersion(), binding.isolatedOwner().algorithmVersion());
		var restored = GeodesicOwnership.restore(42, FINGERPRINT, binding.region(), binding.owners(), i -> { throw new AssertionError(); },
			binding.isolatedOwner(), binding.coarseObservations(), ignored -> {});
		assertEquals(binding.key(), restored.key());
		sameDescriptor(binding.isolatedOwner(), restored.isolatedOwner());
		assertEquals(1, restored.coarseObservations().sample(4, 0), "the separate coarse LAND remains in the raw observations");
		assertTrue(restored.islet().nearestMatch().isEmpty());
		assertSame(restored.isolatedOwner(), restored.ownerAtNode(0));
	}

	private static TerrainSurfaceSampler farStrip(int count) {
		int last = FIRST + (count - 1) * 16;
		return terrain((x, z) -> x == 16 && z >= FIRST && z <= last || x == 1024 && z == 0);
	}
	private static TerrainSurfaceSampler terrain(Land land) {
		return (x, z, sample) -> {
			boolean dry = land.test(x, z);
			sample.set(dry ? 1 : 0, dry ? .75F : .25F, .25F, .5F, 0, 0);
		};
	}
	private static IslandDomainResolver.Request request(TerrainSurfaceSampler terrain, int x, int z) {
		return IslandDomainResolver.Request.create(42, FINGERPRINT, x, z, terrain);
	}
	private static HydrologyDomainDescriptor recode(HydrologyDomainDescriptor d, int version, int spacing) {
		long[] mask = d.coarseLandMask(), coast = d.coastline(), outlets = d.outletBoundary();
		long content = HydrologyDomainIntegrity.hash(d.seed(), d.presetFingerprint().value(), version, d.canonicalAnchorX(), d.canonicalAnchorZ(),
			d.landBounds(), d.samplingBounds(), spacing, 16, d.oceanGuardCells(), mask, coast, outlets);
		return new HydrologyDomainDescriptor(HydrologyDomainId.create(d.seed(), d.presetFingerprint(), d.canonicalAnchorX(), d.canonicalAnchorZ(), version),
			d.seed(), d.presetFingerprint(), version, d.canonicalAnchorX(), d.canonicalAnchorZ(), d.landBounds(), d.samplingBounds(), spacing,
			16, d.oceanGuardCells(), mask, coast, outlets, content);
	}
	private static void sameDescriptor(HydrologyDomainDescriptor a, HydrologyDomainDescriptor b) {
		assertEquals(a.id(), b.id());
		assertEquals(a.seed(), b.seed());
		assertEquals(a.presetFingerprint(), b.presetFingerprint());
		assertEquals(a.algorithmVersion(), b.algorithmVersion());
		assertEquals(a.canonicalAnchorX(), b.canonicalAnchorX());
		assertEquals(a.canonicalAnchorZ(), b.canonicalAnchorZ());
		assertEquals(a.landBounds(), b.landBounds());
		assertEquals(a.samplingBounds(), b.samplingBounds());
		assertEquals(a.coarseSpacing(), b.coarseSpacing());
		assertEquals(a.refinementSpacing(), b.refinementSpacing());
		assertEquals(a.oceanGuardCells(), b.oceanGuardCells());
		assertArrayEquals(a.coarseLandMask(), b.coarseLandMask());
		assertArrayEquals(a.coastline(), b.coastline());
		assertArrayEquals(a.outletBoundary(), b.outletBoundary());
		assertEquals(a.contentHash(), b.contentHash());
	}
	@FunctionalInterface private interface Land { boolean test(int x, int z); }
}
