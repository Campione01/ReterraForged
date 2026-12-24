package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.io.IOException;
import java.util.BitSet;
import java.util.List;
import java.util.function.BooleanSupplier;

import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyBounds;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

/** Compact ownership carried into the next island, including exact land beyond lattice attachment. */
public final class PreparedOwnership {
	private final PreparationLattice lattice;
	private final BitSet owned;
	private final BitSet present;
	private final int tilesX;
	private final HydrologyBounds bounds;
	private final BlockFacts unattached;

	private PreparedOwnership(PreparationLattice lattice, BitSet owned, BitSet present, int tilesX, HydrologyBounds bounds,
		BlockFacts unattached) {
		this.lattice = lattice;
		this.owned = owned;
		this.present = present;
		this.tilesX = tilesX;
		this.bounds = bounds;
		this.unattached = unattached;
	}

	static PreparedOwnership of(PreparationLattice lattice, StoredForm stored, BooleanSupplier cancelled) throws IOException {
		var owned = new BitSet(lattice.nodes());
		var present = new BitSet(stored.tiles.length);
		int minX = lattice.width(), minZ = lattice.height(), maxX = -1, maxZ = -1;
		for (var tile : stored.tiles) {
			LatticeSampler.checkCancelled(cancelled);
			if (tile == null) continue;
			present.set(tile.tz * stored.header.tilesX + tile.tx);
			int i0 = tile.tx * StoredForm.TILE;
			int j0 = tile.tz * StoredForm.TILE;
			int width = Math.min(StoredForm.TILE, lattice.width() - i0);
			int height = Math.min(StoredForm.TILE, lattice.height() - j0);
			for (int j = 0; j < height; j++) {
				int row = (j + StoredForm.APRON_LO) * StoredForm.EDGE + StoredForm.APRON_LO;
				for (int i = 0; i < width; i++) {
					if ((tile.flags[row + i] & StoredForm.OWNED) == 0) continue;
					int x = i0 + i, z = j0 + j;
					owned.set(z * lattice.width() + x);
					minX = Math.min(minX, x);
					minZ = Math.min(minZ, z);
					maxX = Math.max(maxX, x);
					maxZ = Math.max(maxZ, z);
				}
			}
		}
		if (maxX < 0) throw new IOException("REALISTIC solve has no owned nodes");
		double half = lattice.spacing() * 0.5;
		// Conservative inclusive block bounds, including nearest-node rounding near a tile boundary.
		var box = new HydrologyBounds((int) Math.floor(lattice.blockX(minX) - half) - 1,
			(int) Math.floor(lattice.blockZ(minZ) - half) - 1, (int) Math.ceil(lattice.blockX(maxX) + half) + 1,
			(int) Math.ceil(lattice.blockZ(maxZ) + half) + 1);
		var unattached = stored.blockFacts().ownershipOnly();
		var extra = unattached.unattachedBounds();
		if (extra != null) {
			box = new HydrologyBounds(Math.min(box.minX(), extra.x0()), Math.min(box.minZ(), extra.z0()),
				Math.max(box.maxX(), extra.x1() - 1), Math.max(box.maxZ(), extra.z1() - 1));
		}
		return new PreparedOwnership(lattice, owned, present, stored.header.tilesX, box, unattached);
	}

	public HydrologyBounds bounds() { return this.bounds; }
	public int nodes() { return this.owned.cardinality(); }

	static PreparedOwnership ofBounded(PreparationLattice lattice, StoredForm stored, BooleanSupplier cancelled) throws IOException {
		var result = of(lattice, stored, cancelled);
		var bounds = new HydrologyBounds(Math.max(result.bounds.minX(), lattice.originX()),
			Math.max(result.bounds.minZ(), lattice.originZ()), Math.min(result.bounds.maxX(), lattice.maxX()),
			Math.min(result.bounds.maxZ(), lattice.maxZ()));
		return new PreparedOwnership(lattice, result.owned, result.present, result.tilesX, bounds, result.unattached);
	}

	/** A leftover sea ring is not a reason to publish a second island with no land to own. */
	static boolean hasOwnedLand(LatticeSampler.Sampled sampled, BooleanSupplier cancelled) {
		byte[] kinds = sampled.nodeKind();
		byte[] owned = sampled.owned();
		for (int i = 0; i < kinds.length; i++) {
			if ((i & 0xffff) == 0) LatticeSampler.checkCancelled(cancelled);
			if (kinds[i] == HydrologyInput.LAND && owned[i] != 0) return true;
		}
		LatticeSampler.checkCancelled(cancelled);
		return false;
	}

	public boolean owns(int x, int z) {
		if (!this.bounds.contains(x, z)) return false;
		if (this.unattached.unattachedAt(x, z)) return true;
		double inverse = 1.0 / this.lattice.spacing();
		double u = ((double) x - this.lattice.originX()) * inverse;
		double v = ((double) z - this.lattice.originZ()) * inverse;
		int i = (int) Math.floor(u), j = (int) Math.floor(v);
		if (i < 0 || i >= this.lattice.width() || j < 0 || j >= this.lattice.height()
			|| !this.present.get(j / StoredForm.TILE * this.tilesX + i / StoredForm.TILE)) return false;
		int nearestX = (int) Math.floor(u + 0.5), nearestZ = (int) Math.floor(v + 0.5);
		return nearestX < this.lattice.width() && nearestZ < this.lattice.height()
			&& this.owned.get(nearestZ * this.lattice.width() + nearestX);
	}

	static boolean contains(List<PreparedOwnership> previous, long packed) {
		int x = HydrologyDomainDescriptor.unpackX(packed);
		int z = HydrologyDomainDescriptor.unpackZ(packed);
		for (var island : previous) if (island.owns(x, z)) return true;
		return false;
	}
}
