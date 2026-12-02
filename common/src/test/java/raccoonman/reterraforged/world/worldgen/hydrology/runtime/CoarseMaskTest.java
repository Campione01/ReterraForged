package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static raccoonman.reterraforged.world.worldgen.hydrology.runtime.CoarseMask.pack;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class CoarseMaskTest {
	@ParameterizedTest
	@ValueSource(ints = {16, 256})
	void distancesAndBucketEdgesUseTheActualSiteSpacing(int spacing) {
		long[] nodes = {pack(-2, 3), pack(4, -3), pack(-2, -1), pack(-2, -1)};
		CoarseMask mask = CoarseMask.of(spacing, nodes);
		assertEquals(spacing, mask.spacing());
		assertEquals(3, mask.size());
		assertTrue(mask.contains(-2, -1));
		assertFalse(mask.contains(4, 3));
		assertEquals(0L, mask.nearestSq(-2 * spacing, -spacing, 0));
		for (int radius : new int[] {0, 16, 241, 256, 768}) {
			var field = mask.field(radius);
			for (int z = -1025; z <= 1025; z += 41) {
				for (int x = -1025; x <= 1025; x += 43) {
					long exact = brute(nodes, spacing, x, z);
					boolean bounded = exact <= (long) radius * radius;
					assertEquals(bounded, field.within(x, z));
					assertEquals(bounded ? exact : Long.MAX_VALUE, mask.nearestSq(x, z, radius));
				}
			}
		}
	}

	@Test
	void sparseCoordinatesDoNotAllocateTheirEnclosingMaskOrField() {
		int site = 1_000_000, spacing = 16, block = site * spacing;
		CoarseMask mask = CoarseMask.of(spacing, new long[] {pack(-site, -site), pack(site, site), pack(-site, -site)});
		assertEquals(-site, mask.minX());
		assertEquals(site, mask.maxZ());
		assertEquals(2, mask.size());
		assertTrue(mask.contains(-site, -site));
		assertFalse(mask.contains(-site, site));
		assertEquals(17L * 17 + 32L * 32, mask.nearestSq(-block + 17, -block + 32, 768));
		assertEquals(Long.MAX_VALUE, mask.nearestSq(0, 0, 768));
		assertEquals(2.0 * block * block, mask.nearestSq(0, 0));
		var field = mask.field(768);
		assertTrue(field.within(block + 768, block));
		assertFalse(field.within(block + 769, block));
		assertFalse(field.within(block + 768, block + 1));
		assertTrue(field.within(-block, -block + 511));
		assertFalse(field.within(0, 0));
	}

	@Test
	void theLegacyFactoryStillUses256Blocks() {
		assertEquals(256, CoarseMask.of(new long[] {pack(-3, 7)}).spacing());
		assertThrows(IllegalArgumentException.class, () -> CoarseMask.of(0, new long[] {0}));
	}

	@ParameterizedTest
	@ValueSource(ints = {16, 256})
	void nearestSiteUsesSignedCoordinatesRatherThanPackedOrderOrTheAnchor(int spacing) {
		CoarseMask northSouth = CoarseMask.of(spacing, new long[] {pack(0, 1), pack(0, -1)});
		assertEquals(pack(0, -1), northSouth.nearestSite(0, 0), "negative z wins despite unsigned packed-low ordering");
		assertEquals(pack(0, 1), northSouth.nearestSite(0, 1));
		CoarseMask several = CoarseMask.of(spacing, new long[] {pack(-20, 10), pack(1, 0), pack(0, 1)});
		assertEquals(pack(0, 1), several.nearestSite(0, 0), "the nearer sites decide the tie, not the remote canonical anchor");
		assertEquals(pack(1, 0), several.nearestSite(spacing, 0));
	}

	@Test
	void sparseNearestSitesKeepSignedTiesWithoutDenseAllocation() {
		CoarseMask mask = CoarseMask.of(16, new long[] {pack(-1_000_000, -1_000_000), pack(1_000_000, 1_000_000)});
		assertEquals(pack(-1_000_000, -1_000_000), mask.nearestSite(0, 0));
		assertEquals(pack(1_000_000, 1_000_000), mask.nearestSite(0, 1));
	}

	private static long brute(long[] nodes, int spacing, int blockX, int blockZ) {
		long nearest = Long.MAX_VALUE;
		for (long node : nodes) {
			long dx = blockX - (long) CoarseMask.unpackX(node) * spacing, dz = blockZ - (long) CoarseMask.unpackZ(node) * spacing;
			nearest = Math.min(nearest, dx * dx + dz * dz);
		}
		return nearest;
	}
}
