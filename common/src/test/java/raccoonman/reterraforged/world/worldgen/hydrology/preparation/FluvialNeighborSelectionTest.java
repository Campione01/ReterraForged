package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyBounds;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainId;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.IslandDomainResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationResult.SkipReason;

class FluvialNeighborSelectionTest {
	private static final IslandDomainFingerprint FINGERPRINT = new IslandDomainFingerprint("1".repeat(64));

	@Test
	void matchesCoastDistanceThenSpawnAnchorThenId() {
		var spawn = descriptor('f', 0, 0, new HydrologyBounds(-10, -10, 10, 10));
		var closerCoast = descriptor('e', 70, 0, new HydrologyBounds(20, -10, 80, 10));
		var furtherAnchor = descriptor('a', 50, 0, new HydrologyBounds(30, -10, 60, 10));
		var closerAnchor = descriptor('c', -40, 0, new HydrologyBounds(-60, -10, -30, 10));
		var sameDistance = descriptor('b', 0, 40, new HydrologyBounds(-10, 30, 10, 60));
		var candidates = List.of(furtherAnchor, closerAnchor, spawn, sameDistance, closerCoast, closerAnchor);
		assertEquals(List.of(spawn, closerCoast, sameDistance, closerAnchor, furtherAnchor),
			new FluvialIslandSelector().select(spawn, candidates, 5, () -> false).stream().map(FluvialIslandSelector.Candidate::domain).toList());
		assertEquals(List.of(spawn, closerCoast, sameDistance),
			new FluvialIslandSelector().select(spawn, candidates.reversed(), 3, () -> false).stream().map(FluvialIslandSelector.Candidate::domain).toList());
	}

	@Test
	void anchorDistanceDoesNotOverflowAtIntExtremes() {
		var bounds = new HydrologyBounds(Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE);
		var spawn = descriptor('f', Integer.MIN_VALUE, Integer.MIN_VALUE, bounds);
		var far = descriptor('a', Integer.MAX_VALUE, Integer.MAX_VALUE, bounds);
		var near = descriptor('b', 0, Integer.MIN_VALUE, bounds);
		assertEquals(near, new FluvialIslandSelector().select(spawn, List.of(far, near), 2, () -> false).getLast().domain());
	}

	@Test
	void reportsSkippedDiscoveryCandidatesWithoutCountingKnownIslandDuplicates() throws Exception {
		var config = new IslandDomainResolver.Config(256, 16, 2, 10_000, 16, 4096, true, false);
		TerrainSurfaceSampler sampler = (x, z, output) -> output.set(1,
			island(x, z, 0, 384) || island(x, z, 4096, 384) || island(x, z, 8192, 384) || island(x, z, 16384, 2560) ? 1 : 0,
			0.25F, 0.5F, 0, 0);
		var result = PreparationDomains.discoverWithSkips((spawn, cancelled) -> List.of(
			new int[] {256, 0}, new int[] {4096, 0}, new int[] {4352, 0}, new int[] {8192, 0}, new int[] {0, 4096}, new int[] {16384, 0}),
			sampler, BlockPos.ZERO, 42, FINGERPRINT, config, 3 << 20, 2, () -> false);
		assertEquals(List.of(0, 4096), result.domains().stream().map(PreparationDomains.Domain::anchorX).toList());
		assertEquals(List.of(SkipReason.NO_LAND_NEAR_CENTER, SkipReason.DOMAIN_NOT_ENCLOSED, SkipReason.REQUEST_LIMIT),
			result.skipped().stream().map(FluvialPreparationResult.SkippedCandidate::reason).toList());
		assertEquals(List.of(0, 16384, 8192), result.skipped().stream().map(FluvialPreparationResult.SkippedCandidate::x).toList());
		assertEquals(4096, result.skipped().getFirst().z());
		assertFalse(result.skipped().getLast().domainId().isBlank());
		assertTrue(result.skipped().stream().noneMatch(skip -> skip.detail().isBlank()));
		assertThrows(UnsupportedOperationException.class, () -> result.skipped().clear());
	}

	@Test
	void reportsResolvedIslandThatWouldNeedACutLatticeOnlyOnce() throws Exception {
		var config = new IslandDomainResolver.Config(256, 16, 2, 10_000, 16, 4096, true, false);
		TerrainSurfaceSampler sampler = (x, z, output) -> output.set(1, island(x, z, 0, 16) || island(x, z, 4096, 512) ? 1 : 0,
			0.25F, 0.5F, 0, 0);
		var result = PreparationDomains.discoverWithSkips((spawn, cancelled) -> List.of(new int[] {4096, 0}, new int[] {4352, 0}),
			sampler, BlockPos.ZERO, 42, FINGERPRINT, config, 3_000, 2, () -> false);
		assertEquals(1, result.domains().size());
		assertEquals(1, result.skipped().size());
		assertEquals(SkipReason.NEEDS_CUT_LATTICE, result.skipped().getFirst().reason());
		assertEquals(4096, result.skipped().getFirst().x());
	}

	private static boolean island(int x, int z, int centerX, int radius) {
		return Math.abs(x - centerX) <= radius && Math.abs(z) <= radius;
	}

	private static HydrologyDomainDescriptor descriptor(char id, int x, int z, HydrologyBounds bounds) {
		return new HydrologyDomainDescriptor(new HydrologyDomainId(String.valueOf(id).repeat(32)), 42, FINGERPRINT, 2, x, z,
			bounds, bounds, 256, 16, 2, new long[0], new long[0], new long[0], 0);
	}
}
