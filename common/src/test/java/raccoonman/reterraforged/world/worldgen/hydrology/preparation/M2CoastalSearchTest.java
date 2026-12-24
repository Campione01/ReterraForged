package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Optional;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.*;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.CoastalNeighborSearch.Limits;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.CoastalNeighborSearch.Stop;

class M2CoastalSearchTest {
	private static final IslandDomainFingerprint TERRAIN = new IslandDomainFingerprint("b".repeat(64));
	private static final TerrainSurfaceSampler MAP = (x, z, out) -> {
		// A concave primary. The small island across the notch has a zero box gap, but is farther than the island outside the lower arm.
		boolean land = x >= -96 && x <= 112 && z >= -112 && z <= 112
			&& (x <= -32 || z >= 80 || z <= -80)
			|| x >= -32 && x <= 0 && z >= -16 && z <= 16
			|| x >= 64 && x <= 80 && z >= 0 && z <= 16
			|| x >= 64 && x <= 80 && z >= -144 && z <= -144;
		out.set(land ? 1 : 0, land ? 1 : 0, .25F, .5F, 0, 0);
	};

	@Test
	void hiddenIsletAndConcaveCoastRankByFaces() {
		var result = run(new Limits(256, 512, 100_000, 32, 32L << 20), 4);
		assertTrue(result.complete());
		assertTrue(result.envelopeCovered());
		assertEquals(2, result.candidates().size());
		assertEquals(-144, result.candidates().getFirst().domain().canonicalAnchorZ());
		assertEquals(16L * 16, result.candidates().getFirst().coastDistanceSquared());
		assertEquals(0, result.candidates().getLast().domain().canonicalAnchorZ());
		assertTrue(result.candidates().getLast().coastDistanceSquared() > result.candidates().getFirst().coastDistanceSquared());
	}

	@Test
	void capConstantsAndEachExhaustedDimensionSetIncomplete() {
		assertEquals(new Limits(1024, 16_384, 1_250_000, 256, 128L << 20), CoastalNeighborSearch.PRODUCTION);
		assertCapped(Stop.TILES, new Limits(256, 1, 100_000, 32, 32L << 20));
		assertCapped(Stop.SAMPLES, new Limits(256, 512, 1, 32, 32L << 20));
		assertCapped(Stop.CLOSURES, new Limits(256, 512, 100_000, 0, 32L << 20));
		assertCapped(Stop.WORKSPACE, new Limits(256, 512, 100_000, 32, 1));
	}

	@Test
	void rankCertificationIgnoresUnneededTilesButCapsRetainObservedCandidates() {
		var shortRun = run(new Limits(512, 512, 100_000, 32, 32L << 20), 1);
		assertEquals(Stop.RANK_CERTIFIED, shortRun.stop());
		assertTrue(shortRun.complete());
		assertFalse(shortRun.envelopeCovered());
		var partial = run(new Limits(512, shortRun.tiles(), 100_000, 32, 32L << 20), 4);
		assertEquals(Stop.TILES, partial.stop());
		assertFalse(partial.complete());
		assertFalse(partial.candidates().isEmpty());
		assertEquals(shortRun.candidates().getFirst().domain().id(), partial.candidates().getFirst().domain().id());
	}

	@Test
	void budgetIsAnInclusiveStartCutoffWithNoUnlimitedDeadline() {
		assertFalse(FluvialPreparationService.budgetExpired(0, Long.MAX_VALUE));
		assertFalse(FluvialPreparationService.budgetExpired(1, 999));
		assertTrue(FluvialPreparationService.budgetExpired(1, 1000));
		assertFalse(FluvialPreparationService.budgetExpired(Integer.MAX_VALUE, 4000));
	}

	private static void assertCapped(Stop expected, Limits limits) {
		var result = run(limits, 4);
		assertEquals(expected, result.stop());
		assertFalse(result.complete());
		assertFalse(result.envelopeCovered());
	}

	private static CoastalNeighborSearch.Result run(Limits limits, int wanted) {
		var resolver = new CanonicalLandmassResolver();
		var cache = new CanonicalLandmassResolver.SharedCache(7, TERRAIN);
		var base = resolver.scope(new IslandDomainResolver.Request(7, TERRAIN, 0, 0, MAP, () -> false, ignored -> {}), cache);
		var primary = base.resolveContaining(0, 0).orElseThrow();
		var budget = new CoastalNeighborSearch.Budget(limits);
		var terrain = budget.wrap(MAP);
		var scope = resolver.scope(new IslandDomainResolver.Request(7, TERRAIN, 0, 0, terrain, () -> false, ignored -> {}),
			cache, budget::workspace, false);
		var geometry = new CoastalNeighborSearch.Geometry() {
			@Override public GeodesicLandRegion cached(int x, int z) { return scope.cachedRegionAt(x, z); }
			@Override public Optional<GeodesicOwnership> close(int x, int z, Runnable onClosure) { return scope.ownershipAt(x, z, onClosure); }
		};
		return CoastalNeighborSearch.search(primary, wanted, terrain, geometry, budget, budget::workspace,
			HydrologyDomainDescriptor::hasGuardedOutlets, ignored -> false, () -> false, () -> {});
	}
}