package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.function.BiPredicate;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyBounds;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.IslandDomainResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.LandmassKind;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;

class LandmassOwnershipTest {
	private static final PreparationLattice LATTICE = new PreparationLattice(-768, -768, 8, 225, 193, true);
	private static final IslandDomainFingerprint FINGERPRINT = new IslandDomainFingerprint("1".repeat(64));

	@Test
	void aCompletedDomainAnswersMarineOwnershipWithoutAnotherGroundCall() {
		var source = terrain(LandmassOwnershipTest::squares, true);
		var descriptor = resolve(source, 0, 0);
		var cache = new CanonicalLandmassResolver.SharedCache(descriptor.seed(), descriptor.presetFingerprint());
		var calls = new java.util.concurrent.atomic.AtomicInteger();
		var geometry = new LandmassOwnership(descriptor, (x, z, sample) -> {
			calls.incrementAndGet();
			source.sample(x, z, sample);
		}, () -> false, null, cache);
		geometry.prepare();
		int prepared = calls.get();
		assertTrue(geometry.sea(64, 0));
		assertFalse(geometry.sea(192, 0));
		assertEquals(prepared, calls.get());
	}

	@Test
	void thinNeckReattachesUpTo64WithoutChainingOrChangingEitherIdentity() throws Exception {
		for (boolean sameContinent : new boolean[] {true, false}) {
			BiPredicate<Integer, Integer> land = (x, z) -> squares(x, z) || x >= 49 && x <= 207 && z == 8;
			var terrain = terrain(land, sameContinent);
			var a = resolve(terrain, 0, 0);
			var b = resolve(terrain, 256, 0);
			assertFalse(a.id().equals(b.id()), "raw attachment does not merge fixed-grid components");
			var left = sample(a, terrain, land);
			var right = sample(b, terrain, land);
			assertArrayEquals(right.nodeKind(), sample(b, terrain, land).nodeKind());
			assertArrayEquals(left.owned(), sample(a, terrain, land).owned());
			var scope = new CanonicalLandmassResolver().scope(IslandDomainResolver.Request.create(42, FINGERPRINT, 0, 0, terrain));
			int unrepresented = 0;
			for (int n = 0; n < LATTICE.nodes(); n++) {
				int x = LATTICE.blockX(n % LATTICE.width()), z = LATTICE.blockZ(n / LATTICE.width());
				String point = "land at " + x + "," + z;
				if (z == 8 && x > 104 && x < 152) {
					// Reaching either square and its first aligned LAND point takes more than 64 raw steps.
					assertTrue(land.test(x, z), point);
					assertNull(scope.fineSampleForKnownLand(x, z), point);
					assertNull(assertInstanceOf(CanonicalLandmassResolver.Unowned.class, scope.classifyKnownLand(x, z)).closed());
					// Decision 13: unowned within the frozen band's reach of owned LAND (two nodes); farther nodes stay inert.
					assertEquals(x <= 120 ? HydrologyInput.UNOWNED_LAND : HydrologyInput.FOREIGN_LAND, left.nodeKind()[n], point);
					assertEquals(x >= 136 ? HydrologyInput.UNOWNED_LAND : HydrologyInput.FOREIGN_LAND, right.nodeKind()[n], point);
					assertEquals(0, left.owned()[n] + right.owned()[n], point);
					unrepresented++;
				} else if (land.test(x, z)) {
					boolean belongsLeft = x <= 104;
					assertEquals(belongsLeft ? HydrologyInput.LAND : HydrologyInput.FOREIGN_LAND, left.nodeKind()[n], point);
					assertEquals(belongsLeft ? HydrologyInput.FOREIGN_LAND : HydrologyInput.LAND, right.nodeKind()[n], point);
					assertEquals(belongsLeft ? 1 : 0, left.owned()[n], point);
					assertEquals(belongsLeft ? 0 : 1, right.owned()[n], point);
				} else {
					assertFalse(left.nodeKind()[n] == HydrologyInput.LAND || right.nodeKind()[n] == HydrologyInput.LAND, point);
				}
				assertTrue(left.owned()[n] + right.owned()[n] <= 1, "overlapping land/sea ownership");
			}
			assertEquals(5, unrepresented);
			assertEquals(176, left.landNodes());
			assertEquals(176, right.landNodes());
			assertEquals(new CanonicalLandmassResolver.LandProjection(48, 0, 64), scope.projectKnownLand(104, 8));
			assertEquals(new CanonicalLandmassResolver.LandProjection(208, 0, 64), scope.projectKnownLand(152, 8));
		}
	}

	/**
	 * Review B investigation: projecting raw LAND during classification asks only this landmass's own region. The neck's far
	 * end projects onto the other square, which classification answers with the bounded owner test instead of building that
	 * square's region, with the same answer as the canonical labels.
	 */
	@Test
	void classificationNeverBuildsAnotherRegionAndAgreesWithTheCanonicalProjection() {
		BiPredicate<Integer, Integer> land = (x, z) -> squares(x, z) || x >= 49 && x <= 207 && z == 8;
		var terrain = terrain(land, true);
		var left = resolve(terrain, 0, 0);
		var cache = new CanonicalLandmassResolver.SharedCache(left.seed(), left.presetFingerprint());
		var geometry = new LandmassOwnership(left, terrain, () -> false, null, cache);
		geometry.prepare();
		long built = cache.geodesicStats().buildCount();
		var canonical = new CanonicalLandmassResolver().scope(IslandDomainResolver.Request.create(42, FINGERPRINT, 0, 0, terrain));
		for (int x = 49; x <= 207; x++) {
			var site = canonical.projectKnownLand(x, 8);
			boolean ours = site != null && left.id().equals(canonical.ownershipAt(site.x(), site.z()).orElseThrow()
				.ownerAtFine(site.x() / 16, site.z() / 16).id());
			assertEquals(ours, geometry.land(x, 8), "land at " + x + ",8");
			assertFalse(geometry.foreignInOwnRegion(x, 8), "the other square is another region: " + x);
		}
		assertEquals(built, cache.geodesicStats().buildCount(), "classification never builds another landmass's region");
		assertTrue(geometry.otherRegionOwnerTests() > 0, "the far end of the neck was asked through the bounded owner test");
	}

	/** The owner-resolution reach is part of the input contract; the neck test above pins its effect at two nodes. */
	@Test
	void theOwnerResolutionReachIsTheFrozenBandOfTwoNodes() {
		assertEquals(2, NodeKindBuilder.OWNER_RESOLUTION_REACH);
		assertEquals(raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologySolver.FROZEN_BAND, NodeKindBuilder.OWNER_RESOLUTION_REACH);
	}

	@Test
	void aVisibleNeckIsOneDomainWithBothCoarseSeeds() throws Exception {
		BiPredicate<Integer, Integer> land = (x, z) -> squares(x, z) || x >= 49 && x <= 207 && z >= 0 && z <= 16;
		var terrain = terrain(land, false);
		var left = resolve(terrain, 0, 0);
		var right = resolve(terrain, 256, 0);
		assertEquals(left.id(), right.id());
		var a = sample(left, terrain, land);
		var b = sample(right, terrain, land);
		assertArrayEquals(a.nodeKind(), b.nodeKind());
		assertArrayEquals(a.owned(), b.owned());
		assertEquals(395, a.landNodes());
	}

	@Test
	void independentFineLandKeepsItsWetTerminalAndCoarseSeaStopsAt768() throws Exception {
		BiPredicate<Integer, Integer> land = (x, z) -> Math.abs(x) <= 16 && Math.abs(z) <= 16
			|| x >= 736 && x <= 752 && Math.abs(z) <= 8;
		var terrain = terrain(land, true);
		var descriptor = resolve(terrain, 0, 0);
		var islet = resolve(terrain, 744, 0);
		assertEquals(LandmassKind.FINE_ONLY, islet.canonicalKind().orElseThrow());
		assertNotEquals(descriptor.id(), islet.id());
		var coarse = sample(descriptor, terrain, land);
		var fine = sample(islet, terrain, land);
		assertEquals(0, coarse.owned()[index(744, 0)]);
		assertEquals(HydrologyInput.LAND, fine.nodeKind()[index(744, 0)]);
		assertEquals(1, fine.owned()[index(744, 0)]);
		assertEquals(HydrologyInput.OCEAN, fine.nodeKind()[index(760, 0)]);
		assertEquals(0, fine.owned()[index(760, 0)], "a guarded wet terminal does not grant a marine write");
		var coarseGeometry = new LandmassOwnership(descriptor, terrain, () -> false);
		var fineGeometry = new LandmassOwnership(islet, terrain, () -> false);
		assertTrue(coarseGeometry.sea(768, 0));
		assertFalse(fineGeometry.sea(768, 0));
		assertFalse(coarseGeometry.sea(776, 0));
		assertTrue(fineGeometry.sea(776, 0));
	}

	@Test
	void tiesUseTheWorldCoarseLandEvenWhenTheOtherDomainWasNeverComputed() {
		var terrain = terrain((x, z) -> squares(x, z), false);
		var left = resolve(terrain, 0, 0);
		var right = resolve(terrain, 256, 0);
		var a = new LandmassOwnership(left, terrain, () -> false);
		var b = new LandmassOwnership(right, terrain, () -> false);
		assertTrue(a.sea(128, 0));
		assertFalse(b.sea(128, 0));
		assertFalse(a.sea(129, 0));
		assertTrue(b.sea(129, 0));
	}

	@Test
	void isolatedNearbyCoarseSiteDoesNotStealAConnectedLandFringe() {
		var terrain = terrain((x, z) -> x >= 0 && x <= 224 && z == 0 || x == 256 && z == 0, true);
		var a = new LandmassOwnership(resolve(terrain, 0, 0), terrain, () -> false);
		var b = new LandmassOwnership(resolve(terrain, 256, 0), terrain, () -> false);
		b.prepare();
		a.prepare();
		assertEquals(new HydrologyBounds(0, 0, 224, 0), a.seedBounds());
		assertEquals(new HydrologyBounds(256, 0, 256, 0), b.seedBounds());
		assertTrue(b.siteRegionOwns(224, 0), "the old Euclidean rule would favor B");
		assertTrue(a.land(224, 0));
		assertFalse(b.land(224, 0));
		assertTrue(b.land(256, 0));
		assertFalse(a.land(256, 0));
	}

	@Test
	void aTrueLandNeckUsesGeodesicTiesAndReusesOneSharedRegion() {
		// The physical path joins the sites outside the bounded coarse-edge window, leaving two canonical coarse IDs.
		var terrain = terrain((x, z) -> z == 0 && (x >= 0 && x <= 16 || x >= 240 && x <= 256)
			|| (x == 16 || x == 240) && z >= 0 && z <= 800 || z == 800 && x >= 16 && x <= 240, true);
		var left = resolve(terrain, 0, 0);
		var right = resolve(terrain, 256, 0);
		assertFalse(left.id().equals(right.id()));
		var cache = new CanonicalLandmassResolver.SharedCache(left.seed(), left.presetFingerprint());
		var a = new LandmassOwnership(left, terrain, () -> false, null, cache);
		var b = new LandmassOwnership(right, terrain, () -> false, null, cache);
		a.prepare();
		b.prepare();
		assertEquals(new HydrologyBounds(0, 0, 128, 800), a.seedBounds());
		assertEquals(new HydrologyBounds(144, 0, 256, 800), b.seedBounds());
		assertTrue(a.land(128, 800));
		assertFalse(b.land(128, 800));
		assertFalse(a.land(144, 800));
		assertTrue(b.land(144, 800));
		assertEquals(a.geometryArtifacts().getFirst().key(), b.geometryArtifacts().getFirst().key());
		assertEquals(0, b.geodesicNanos());
	}

	private static NodeKindBuilder.Result sample(HydrologyDomainDescriptor descriptor, TerrainSurfaceSampler terrain,
		BiPredicate<Integer, Integer> land) throws Exception {
		var geometry = new LandmassOwnership(descriptor, terrain, () -> false);
		geometry.prepare();
		float[] elevation = new float[LATTICE.nodes()];
		byte[] candidates = new byte[LATTICE.nodes()];
		long[] riverMaps = new long[LATTICE.nodes()];
		for (int n = 0; n < candidates.length; n++) {
			int x = LATTICE.blockX(n % LATTICE.width()), z = LATTICE.blockZ(n / LATTICE.width());
			boolean onLand = land.test(x, z);
			elevation[n] = onLand ? .75F : .25F;
			if (onLand && geometry.land(x, z)) candidates[n] = NodeKindBuilder.CANDIDATE;
		}
		int count = NodeKindBuilder.initialFlood(LATTICE, candidates, descriptor.coarseLandMask(), descriptor.coarseSpacing(),
			descriptor.canonicalAnchorX(), descriptor.canonicalAnchorZ(), () -> false, null);
		count += NodeKindBuilder.completePartition(LATTICE, candidates, () -> false, null);
		return NodeKindBuilder.classify(LATTICE, elevation, candidates, riverMaps, .5F, () -> false, ignored -> false, count, geometry);
	}

	private static HydrologyDomainDescriptor resolve(TerrainSurfaceSampler terrain, int x, int z) {
		return new CanonicalLandmassResolver().resolveContaining(IslandDomainResolver.Request.create(42, FINGERPRINT, x, z, terrain)).orElseThrow();
	}

	private static boolean squares(int x, int z) {
		return x >= -48 && x <= 48 && z >= -48 && z <= 48 || x >= 208 && x <= 304 && z >= -48 && z <= 48;
	}

	private static TerrainSurfaceSampler terrain(BiPredicate<Integer, Integer> land, boolean sameContinent) {
		return (x, z, out) -> {
			boolean onLand = land.test(x, z);
			out.set(onLand ? 1 : 0, onLand ? .75F : .25F, .25F, .5F, sameContinent || x < 128 ? 0 : 1, 0);
		};
	}

	private static int index(int x, int z) {
		return (z - LATTICE.originZ()) / LATTICE.spacing() * LATTICE.width() + (x - LATTICE.originX()) / LATTICE.spacing();
	}
}
