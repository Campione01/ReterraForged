package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.Set;
import java.util.SplittableRandom;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RegularMemoryProjection.Land;

/** The counts of a land mask against what they stand for, node by node. */
class LandCountsTest {
	private static HydrologyDomainDescriptor masked(HydrologyDomainDescriptor base, int step, Set<Long> samples) {
		return new HydrologyDomainDescriptor(base.id(), base.seed(), base.presetFingerprint(), base.algorithmVersion(), 0, 0, base.landBounds(),
			base.samplingBounds(), step, step, 2, samples.stream().mapToLong(Long::longValue).toArray(), new long[0], new long[0], 0L);
	}

	private static boolean land(Set<Long> samples, long x, long z) { return samples.contains(HydrologyDomainDescriptor.pack((int) x, (int) z)); }

	/** A node counts when the land of a sample can begin right beside it, and no sea can be there when all samples around it are land. */
	private static Land counted(Set<Long> samples, int step, PreparationLattice lattice, int square) {
		int reach = 0, open = 0, donors = 0, spacing = lattice.spacing();
		var pages = new HashSet<Integer>();
		for (int row = 0; row < lattice.height(); row++) for (int col = 0; col < lattice.width(); col++) {
			long x = lattice.originX() + (long) col * spacing, z = lattice.originZ() + (long) row * spacing;
			boolean near = false, whole = true;
			for (long j = Math.floorDiv(z, step) - 2; j <= Math.floorDiv(z, step) + 3; j++) for (long i = Math.floorDiv(x, step) - 2; i <= Math.floorDiv(x, step) + 3; i++) {
				long across = Math.max(Math.abs(x - i * step), Math.abs(z - j * step));
				if (across <= step + spacing) near |= land(samples, i, j);
				// The corners of every square with this node inside or on its side.
				if (i >= Math.ceilDiv(x, step) - 1 && i <= Math.floorDiv(x, step) + 1 && j >= Math.ceilDiv(z, step) - 1 && j <= Math.floorDiv(z, step) + 1) {
					whole &= land(samples, i, j);
				}
			}
			if (!near) {
				assertTrue(!whole);
				continue;
			}
			reach++;
			if (!whole) open++;
			pages.add((row * lattice.width() + col) / 32);
			boolean outer = false;
			for (long[] beside : new long[][] {{x - spacing, z}, {x + spacing, z}, {x, z - spacing}, {x, z + spacing}}) {
				outer |= Math.floorDiv(beside[0], square) != Math.floorDiv(x, square) || Math.floorDiv(beside[1], square) != Math.floorDiv(z, square);
			}
			if (outer) donors++;
		}
		return new Land(reach, Math.ceilDiv(open, 4), pages.size(), donors);
	}

	@Test
	void everyNodeBesideThePromisedLandIsCountedOnce() {
		var base = LandmassPreparationTest.descriptor(TestContexts.preset());
		var random = new SplittableRandom(20261223);
		for (int i = 0; i < 300; i++) {
			boolean fine = i % 4 == 0;
			int step = new int[] {16, 64, 256}[i % 3], spacing = fine ? 4 + 4 * random.nextInt(2) : 8 + 4 * random.nextInt(3);
			int width = 3 + random.nextInt(68), height = 3 + random.nextInt(68);
			var lattice = new PreparationLattice(4 * random.nextInt(-1500, 1500), 4 * random.nextInt(-1500, 1500), spacing, width, height, true);
			var samples = new HashSet<Long>();
			double share = random.nextDouble();
			// Samples outside the frame reach into it too.
			for (int z = Math.floorDiv(lattice.originZ(), step) - 3; z <= Math.floorDiv(lattice.maxZ(), step) + 3; z++) {
				for (int x = Math.floorDiv(lattice.originX(), step) - 3; x <= Math.floorDiv(lattice.maxX(), step) + 3; x++) {
					if (random.nextDouble() < share) samples.add(HydrologyDomainDescriptor.pack(x, z));
				}
			}
			var profile = fine ? new AdaptiveDrainage.Profile(128, 32, 4) : new AdaptiveDrainage.Profile(256, 64, 8);
			int square = spacing == profile.thalweg() ? profile.middle() : profile.coarse();
			assertEquals(counted(samples, step, lattice, square), LandCounts.of(masked(base, step, samples), lattice, profile), "case " + i);
		}
	}
}
