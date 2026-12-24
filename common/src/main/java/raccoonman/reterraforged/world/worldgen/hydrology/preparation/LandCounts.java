package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.BitSet;

import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.EpochEnvelope;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RegularMemoryProjection.Land;

/** Counts on a lattice what the land mask of a landmass promises, before any terrain is sampled. */
final class LandCounts {
	/** Of the nodes in the squares that the coast crosses, one of so many lies in the sea right beside the land. */
	private static final int COAST_NODES_PER_TERMINAL = 4;

	private LandCounts() {}

	/** The nodes of a lattice that can lie on the land of the mask or right beside it. */
	static int reach(HydrologyDomainDescriptor descriptor, PreparationLattice lattice) {
		// The squares of the profile only tell which of them have a neighbour in another one.
		return of(descriptor, lattice, new AdaptiveDrainage.Profile(256, 64, 8)).reach();
	}

	/**
	 * A square between four samples of the mask counts as land in full when one of the four is land, and so do the nodes right beside it.
	 * The landmass can have more nodes than that only where land that no sample met takes more room than all the sea in those squares. The
	 * solve counts its nodes itself before it makes anything for them.
	 */
	static Land of(HydrologyDomainDescriptor descriptor, PreparationLattice lattice, AdaptiveDrainage.Profile profile) {
		int step = descriptor.coarseSpacing(), spacing = lattice.spacing(), width = lattice.width();
		long x0 = lattice.originX(), z0 = lattice.originZ();
		// The first sample to look at lies before every square that reaches the first node.
		long west = Math.floorDiv(x0 - spacing - 1, step), north = Math.floorDiv(z0 - spacing - 1, step);
		int rows = Math.toIntExact(Math.floorDiv((long) lattice.maxZ() + spacing, step) - north + 1);
		var samples = new BitSet[rows + 1];
		for (int i = 0; i <= rows; i++) samples[i] = new BitSet();
		for (long sample : descriptor.coarseLandMask()) {
			long x = HydrologyDomainDescriptor.unpackX(sample) - west, z = HydrologyDomainDescriptor.unpackZ(sample) - north;
			if (x >= 0 && z >= 0 && z <= rows) samples[(int) z].set(Math.toIntExact(x));
		}
		// Of the squares behind each row of samples: those with land at one corner, and at all four.
		var touched = new BitSet[rows];
		var whole = new BitSet[rows];
		for (int i = 0; i < rows; i++) {
			var any = (BitSet) samples[i].clone();
			any.or(samples[i + 1]);
			any.or(any.get(1, Math.max(1, any.length())));
			touched[i] = any;
			var all = (BitSet) samples[i].clone();
			all.and(samples[i + 1]);
			all.and(all.get(1, Math.max(1, all.length())));
			whole[i] = all;
		}

		int square = profile.square(spacing);
		var outer = new int[width + 1];
		for (int col = 0; col < width; col++) {
			outer[col + 1] = outer[col] + (AdaptiveDrainage.Profile.besideSquare(x0 + (long) col * spacing, spacing, square) ? 1 : 0);
		}
		int reach = 0, certain = 0, pages = 0, donors = 0, lastPage = -1;
		for (int row = 0; row < lattice.height(); row++) {
			long z = z0 + (long) row * spacing;
			boolean all = AdaptiveDrainage.Profile.besideSquare(z, spacing, square);
			var land = new BitSet();
			for (long i = Math.floorDiv(z - spacing - 1, step) - north, last = Math.floorDiv(z + spacing, step) - north; i <= last; i++) {
				land.or(touched[(int) i]);
			}
			for (int cell = land.nextSetBit(0), next = 0; cell >= 0;) {
				int end = land.nextClearBit(cell);
				int from = (int) Math.max(next, Math.ceilDiv((west + cell) * step - spacing - x0, spacing));
				int to = (int) Math.min(width, Math.floorDiv((west + end) * step + spacing - x0, spacing) + 1);
				if (from < to) {
					reach += to - from;
					donors += all ? to - from : outer[to] - outer[from];
					int first = (int) (((long) row * width + from) / EpochEnvelope.PAGE_NODES);
					int behind = (int) (((long) row * width + to - 1) / EpochEnvelope.PAGE_NODES);
					pages += behind - Math.max(first - 1, lastPage);
					lastPage = behind;
					next = to;
				}
				cell = land.nextSetBit(end);
			}
			// A node on the side between two squares needs both.
			var inner = (BitSet) whole[(int) (Math.floorDiv(z - 1, step) - north)].clone();
			inner.and(whole[(int) (Math.floorDiv(z, step) - north)]);
			for (int cell = inner.nextSetBit(0); cell >= 0;) {
				int end = inner.nextClearBit(cell);
				long from = Math.max(0L, Math.floorDiv((west + cell) * step - x0, spacing) + 1);
				long to = Math.min(width, Math.ceilDiv((west + end) * step - x0, spacing));
				certain += (int) Math.max(0L, to - from);
				cell = inner.nextSetBit(end);
			}
		}
		return new Land(reach, Math.ceilDiv(reach - certain, COAST_NODES_PER_TERMINAL), pages, donors);
	}
}
