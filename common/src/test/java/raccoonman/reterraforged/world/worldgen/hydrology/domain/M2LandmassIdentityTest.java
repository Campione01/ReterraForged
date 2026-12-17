package raccoonman.reterraforged.world.worldgen.hydrology.domain;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Arrays;
import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;

class M2LandmassIdentityTest {
	private static final long SEED = 0x5000_0000_0000_002aL;
	private static final IslandDomainFingerprint TERRAIN = new IslandDomainFingerprint("a".repeat(64));

	@Test
	void disconnectedFineOwnsItsWholeMaskAndRawWaterGapCannotBorrowCoarse() {
		TerrainSurfaceSampler sampler = (x, z, out) -> {
			boolean mainland = x >= -64 && x <= 0 && Math.abs(z) <= 64;
			boolean islet = x >= 32 && x <= 48 && z >= 0 && z <= 16;
			boolean rawOnly = x == 3 && z == 0;
			surface(out, mainland || islet || rawOnly, false);
		};
		var scope = scope(sampler);
		var coarse = scope.resolveContaining(0, 0).orElseThrow();
		var fine = scope.resolveContaining(32, 0).orElseThrow();
		assertEquals(LandmassKind.FINE_ONLY, fine.canonicalKind().orElseThrow());
		assertEquals(LandmassKind.COARSE, coarse.canonicalKind().orElseThrow());
		assertNotEquals(coarse.id(), fine.id());
		assertEquals(fine.id(), scope.resolveContaining(37, 3).orElseThrow().id());
		assertEquals(fine.id(), scope(sampler).resolveContaining(48, 16).orElseThrow().id());
		assertInstanceOf(CanonicalLandmassResolver.Unowned.class, scope.resolveDetailed(3, 0));
		assertEquals(4, fine.coarseLandMask().length);
		assertTrue(fine.hasGuardedOutlets());
	}

	@Test
	void wetFacesPreserveOrientationAndOnlyExteriorGuardProvidesOutlets() {
		TerrainSurfaceSampler sampler = (x, z, out) -> {
			boolean square = x >= -64 && x <= 64 && z >= -64 && z <= 64;
			boolean lake = x == 16 && z == 16;
			surface(out, square && !lake, lake);
		};
		var scope = scope(sampler);
		var first = scope.ownershipAt(0, 0).orElseThrow();
		var owner = first.ownerAtFine(0, 0);
		assertTrue(Arrays.binarySearch(owner.coastline(), CanonicalCoast.pack(8, 16)) >= 0);
		assertTrue(Arrays.binarySearch(owner.coastline(), CanonicalCoast.pack(0, -72)) >= 0);
		assertTrue(Arrays.binarySearch(owner.outletBoundary(), CanonicalCoast.pack(0, -80)) >= 0);
		assertTrue(Arrays.binarySearch(owner.outletBoundary(), CanonicalCoast.pack(16, 16)) < 0);
		var restored = GeodesicOwnership.restore(SEED, TERRAIN, first.region(), first.owners(), first::sourceOwnerOrdinal,
			null, first.coarseObservations(), ignored -> {});
		assertEquals(first.key(), restored.key());
		assertArrayEquals(owner.coastline(), restored.ownerAtFine(0, 0).coastline());
	}

	private static void surface(TerrainSurfaceSampler.Sample out, boolean land, boolean inlandWet) {
		out.set(land || inlandWet ? 1 : 0, land ? 1 : 0, .25F, .5F, 0, 0);
	}

	private static CanonicalLandmassResolver.Scope scope(TerrainSurfaceSampler sampler) {
		return new CanonicalLandmassResolver().scope(new IslandDomainResolver.Request(SEED, TERRAIN, 0, 0, sampler, () -> false, ignored -> {}));
	}
}