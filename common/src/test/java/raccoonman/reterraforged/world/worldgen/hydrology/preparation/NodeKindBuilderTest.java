package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Random;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyBounds;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.LandmassLimitException;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.InputRules;

/** Both scans against the searches they replace. */
class NodeKindBuilderTest {
	@Test
	void oneScanConnectsAsFloodAndPartition() throws Exception {
		var random = new Random(41);
		int clear = 0, refused = 0;
		for (int round = 0; round < 400; round++) {
			var lattice = new PreparationLattice(-160, 320, 16, 9 + random.nextInt(30), 9 + random.nextInt(30), true);
			int clearance = 1 + random.nextInt(5), width = lattice.width(), height = lattice.height();
			byte[] candidates = new byte[lattice.nodes()];
			boolean border = false;
			for (int i = random.nextInt(60); i > 0; i--) {
				// Most rounds keep the frame free, the others may hit it by one node.
				int inset = round % 4 == 0 ? 0 : clearance;
				if (width <= 2 * inset || height <= 2 * inset) break;
				int x = inset + random.nextInt(width - 2 * inset), z = inset + random.nextInt(height - 2 * inset);
				candidates[z * width + x] = NodeKindBuilder.CANDIDATE;
				border |= x < clearance || z < clearance || x >= width - clearance || z >= height - clearance;
			}
			byte[] expected = candidates.clone(), actual = candidates.clone();
			var flood = new NodeKindBuilder.BorderContact();
			int land = NodeKindBuilder.initialFlood(lattice, expected, new long[] {HydrologyDomainDescriptor.pack(0, 25)}, 16, 0, 0, () -> false, flood);
			land += NodeKindBuilder.completePartition(lattice, expected, () -> false, flood);
			flood.requireClearance(lattice, clearance);
			var scan = new NodeKindBuilder.BorderContact();
			int found = NodeKindBuilder.connectClear(lattice, actual, clearance, () -> false, scan);
			assertEquals(border, flood.hit());
			if (border) {
				refused++;
				assertEquals(-1, found);
				assertArrayEquals(candidates, actual);
				continue;
			}
			clear++;
			assertEquals(land, found);
			assertArrayEquals(expected, actual);
			scan.requireClearance(lattice, clearance);
			assertFalse(scan.hit());
			assertEquals(withinExtent(flood, lattice), withinExtent(scan, lattice));
		}
		assertTrue(clear > 100 && refused > 40, clear + " clear, " + refused + " at the border");
	}

	// The extent of the LAND, read through the limit it is checked against.
	private static String withinExtent(NodeKindBuilder.BorderContact contact, PreparationLattice lattice) {
		int limit = CanonicalLandmassResolver.Limits.PRODUCTION.maxExtentBlocks();
		var result = new StringBuilder();
		for (int side = 0; side < 4; side++) {
			int reach = 0;
			for (int step = 1024; step > 0; step /= 2) {
				int far = reach + step - 1024;
				var seeds = switch (side) {
					case 0 -> new HydrologyBounds(far, 0, far + limit, 0);
					case 1 -> new HydrologyBounds(-far - limit, 0, -far, 0);
					case 2 -> new HydrologyBounds(0, far, 0, far + limit);
					default -> new HydrologyBounds(0, -far - limit, 0, -far);
				};
				try {
					contact.requireCanonicalExtent(lattice, seeds, CanonicalLandmassResolver.Limits.PRODUCTION);
					reach += step;
				} catch (LandmassLimitException beyond) {
					// The LAND ends before this reach.
				}
			}
			result.append(reach).append(' ');
		}
		return result.toString();
	}

	@Test
	void theRingGrowsAsTheFullSearch() {
		var random = new Random(17);
		byte[] kinds = {HydrologyInput.LAND, HydrologyInput.OCEAN, HydrologyInput.OUTSIDE};
		for (int round = 0; round < 300; round++) {
			int width = 1 + random.nextInt(40), height = 1 + random.nextInt(40), ring = random.nextInt(10) - 1;
			double land = round % 3 == 0 ? 0.02 : random.nextDouble(), sea = random.nextDouble();
			byte[] kind = new byte[width * height];
			for (int i = 0; i < kind.length; i++) kind[i] = random.nextDouble() < land ? kinds[0] : random.nextDouble() < sea ? kinds[1] : kinds[2];
			assertArrayEquals(fullSearch(kind, width, height, ring), InputRules.ownership(kind, width, height, ring), "round " + round);
		}
	}

	// As it was with every LAND node in the queue.
	private static byte[] fullSearch(byte[] kind, int width, int height, int ring) {
		int[] dist = new int[kind.length], queue = new int[kind.length];
		Arrays.fill(dist, Integer.MAX_VALUE);
		int tail = 0;
		for (int i = 0; i < kind.length; i++) {
			if (kind[i] != HydrologyInput.LAND) continue;
			dist[i] = 0;
			queue[tail++] = i;
		}
		for (int head = 0; head < tail; head++) {
			int c = queue[head];
			if (dist[c] >= ring) continue;
			for (int j = 0; j < kind.length; j++) {
				if (Math.abs(j % width - c % width) > 1 || Math.abs(j / width - c / width) > 1) continue;
				if (dist[j] != Integer.MAX_VALUE || kind[j] != HydrologyInput.OCEAN) continue;
				dist[j] = dist[c] + 1;
				queue[tail++] = j;
			}
		}
		byte[] owned = new byte[kind.length];
		for (int i = 0; i < owned.length; i++) owned[i] = (byte) (dist[i] <= ring && kind[i] != HydrologyInput.OUTSIDE ? 1 : 0);
		return owned;
	}
}
